package com.navier.app.device

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.navier.app.Graph
import com.navier.app.MainActivity
import com.navier.app.NavierApp
import com.navier.app.R
import com.navier.app.core.Alert
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.route.Proposal
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ChaseService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var updates: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = (application as NavierApp).graph
        when (intent?.action) {
            ACTION_STOP -> {
                graph.endChase()
                return START_NOT_STICKY
            }
            ACTION_REFUSE -> {
                graph.pilot.refuse()
                return START_NOT_STICKY
            }
        }
        val base = if (graph.location.permitted()) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        val talking = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && graph.canTalk()
        val started = talking && enter(graph, base or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) || enter(graph, base)
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        updates?.cancel()
        updates = scope.launch {
            combine(graph.chasing, graph.engine.world.map(::summary)) { chasing, text -> chasing to text }.distinctUntilChanged().collect { (chasing, text) ->
                if (graph.engaged) getSystemService(NotificationManager::class.java).notify(ONGOING_ID, ongoing(chasing, text))
            }
        }
        return START_NOT_STICKY
    }

    private fun enter(graph: Graph, type: Int) = runCatching {
        ServiceCompat.startForeground(this, ONGOING_ID, ongoing(graph.chasing.value, summary(graph.engine.world.value)), type)
    }.isSuccess

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (rootIntent?.component?.className == MainActivity::class.java.name) (application as NavierApp).graph.onSwipedAway()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as NavierApp).graph.onServiceTimeout()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        getSystemService(NotificationManager::class.java).cancel(ONGOING_ID)
        super.onDestroy()
    }

    private fun summary(world: World): String {
        val strike = world.nearestStrikeKm?.let { "Fulmine più vicino a ${it.roundToInt()} km" }
        val user = world.user
        val cell = if (user == null) null else world.cells.minByOrNull { Geo.distanceKm(user.point, it.center) }
            ?.let { "cella ${it.id} a ${Geo.distanceKm(user.point, it.center).roundToInt()} km" }
        return listOfNotNull(strike, cell).joinToString(" · ").replaceFirstChar { it.uppercase() }
            .ifEmpty { "Nessuna cella vicina" }
    }

    private fun ongoing(chasing: Boolean, text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ChaseService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (chasing) "Caccia in corso" else "Registrazione in corso")
            .setContentText(text)
            .setContentIntent(openApp(this))
            .addAction(0, "Termina", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val ACTION_STOP = "com.navier.app.STOP_CHASE"
        private const val ACTION_REFUSE = "com.navier.app.REFUSE_ROUTE"
        private const val CHANNEL_ONGOING = "chase"
        private const val CHANNEL_ALERTS = "alerts"
        private const val CHANNEL_ROUTE = "route"
        private const val ONGOING_ID = 1
        private const val PROPOSAL_ID = 2
        private const val ALERT_ID = 100

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ChaseService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ChaseService::class.java))
        }

        fun prepare(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.cancel(ONGOING_ID)
            manager.createNotificationChannels(
                listOf(
                    NotificationChannel(CHANNEL_ONGOING, "Caccia e registrazione", NotificationManager.IMPORTANCE_LOW),
                    NotificationChannel(CHANNEL_ALERTS, "Allarmi di sicurezza", NotificationManager.IMPORTANCE_HIGH),
                    NotificationChannel(CHANNEL_ROUTE, "Cambi di percorso", NotificationManager.IMPORTANCE_HIGH),
                ),
            )
        }

        fun notify(context: Context, alert: Alert) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return
            manager.notify(
                ALERT_ID + (alert.rule.hashCode() and 0x7FFFFFFF) % 1000,
                NotificationCompat.Builder(context, CHANNEL_ALERTS)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(alert.title)
                    .setContentText(alert.message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(alert.message))
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(openApp(context))
                    .setAutoCancel(true)
                    .setTimeoutAfter(600_000)
                    .build(),
            )
        }

        fun propose(context: Context, proposal: Proposal?) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (proposal == null) {
                manager.cancel(PROPOSAL_ID)
                return
            }
            val accept = PendingIntent.getActivity(
                context, 2, Intent(context, AcceptActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
            )
            val refuse = PendingIntent.getService(
                context, 3, Intent(context, ChaseService::class.java).setAction(ACTION_REFUSE), PendingIntent.FLAG_IMMUTABLE,
            )
            manager.notify(
                PROPOSAL_ID,
                NotificationCompat.Builder(context, CHANNEL_ROUTE)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(proposal.title)
                    .setContentText(proposal.detail)
                    .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(accept)
                    .addAction(0, "Cambia in Maps", accept)
                    .addAction(0, "Annulla", refuse)
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .build(),
            )
        }

        private fun openApp(context: Context) = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
