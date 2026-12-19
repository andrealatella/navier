package com.navier.app.ui.panels

import android.app.DatePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.navier.app.R
import com.navier.app.core.Alert
import com.navier.app.engine.Mode
import com.navier.app.session.RecordingState
import com.navier.app.session.SessionInfo
import com.navier.app.session.SessionReport
import com.navier.app.ui.Format
import com.navier.app.ui.HomeState
import com.navier.app.ui.kit.Action
import com.navier.app.ui.kit.Dot
import com.navier.app.ui.kit.Icon
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Section
import com.navier.app.ui.kit.Segmented
import com.navier.app.ui.kit.Slider
import com.navier.app.ui.kit.SmallIcon
import com.navier.app.ui.kit.Stat
import com.navier.app.ui.kit.Tile
import com.navier.app.ui.kit.Tone
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.tap
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val SPEEDS = listOf(1 to "1×", 5 to "5×", 20 to "20×", 60 to "60×")

@Composable
fun JournalPanel(state: HomeState, recording: RecordingState?, alerts: List<Alert>, mode: Mode) {
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = opened != null) { opened = null }
    val name = opened
    if (name != null) Report(state, name) { opened = null } else Overview(state, recording, alerts, mode) { opened = it }
}

@Composable
private fun Overview(state: HomeState, recording: RecordingState?, alerts: List<Alert>, mode: Mode, onOpen: (String) -> Unit) {
    var sessions by remember { mutableStateOf(emptyList<SessionInfo>()) }
    LaunchedEffect(recording == null) { sessions = state.graph.library.list() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(PanelPadding)) {
        Txt("Diario", style = Type.Display)
        Spacer(Modifier.height(14.dp))
        if (recording == null) {
            Action("Registra la sessione", Modifier.fillMaxWidth(), R.drawable.ic_record, enabled = mode == Mode.Live) { state.graph.toggleRecording() }
        } else {
            Tile(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(Ink.Severe)
                    Txt("Registrazione dalle ${Format.clock(recording.since)}", Modifier.weight(1f).padding(start = 10.dp), style = Type.Label)
                    Txt(Format.bytes(recording.bytes), style = Type.Small, color = Ink.Muted)
                }
                Action("Ferma", Modifier.fillMaxWidth().padding(top = 14.dp), R.drawable.ic_stop, Tone.DANGER) { state.graph.toggleRecording() }
            }
        }

        Section("Sessioni")
        val finished = sessions.filter { it.name != recording?.session }
        if (finished.isEmpty()) Txt("Le sessioni registrate si possono rivedere sulla mappa e riassumere in un rapporto.", style = Type.Small, color = Ink.Muted)
        for (session in finished) Row(
            Modifier.fillMaxWidth().tap("Apri sessione", shrink = 0.98f) { onOpen(session.name) }.padding(vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Txt(Format.dayClock(session.start))
                Txt(Format.bytes(session.bytes), style = Type.Small, color = Ink.Faint)
            }
            Icon(R.drawable.ic_forward, size = 18.dp, color = Ink.Faint)
        }

        Section("Archivio radar")
        Archive(state, mode)

        if (alerts.isNotEmpty()) {
            Section("Allarmi recenti")
            for (alert in alerts.takeLast(12).reversed()) AlertLine(alert.created, alert.priority, alert.title, alert.message)
        }
    }
}

@Composable
private fun Archive(state: HomeState, mode: Mode) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    var daysBack by rememberSaveable { mutableIntStateOf(1) }
    var hour by rememberSaveable { mutableFloatStateOf(16f) }
    var speed by rememberSaveable { mutableIntStateOf(20) }
    val day = LocalDate.now(zone).minusDays(daysBack.toLong())
    Txt("Rivivi un temporale con le immagini originali della Protezione Civile. I fulmini non sono disponibili.", style = Type.Small, color = Ink.Muted)
    Tile(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallIcon(R.drawable.ic_back, "Giorno precedente") { daysBack++ }
            Txt(
                day.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ITALY)).replaceFirstChar { it.uppercase() },
                Modifier.weight(1f).tap("Scegli la data") {
                    DatePickerDialog(context, R.style.Theme_Navier_Calendar, { _, year, month, date ->
                        daysBack = ChronoUnit.DAYS.between(LocalDate.of(year, month + 1, date), LocalDate.now(zone)).toInt().coerceAtLeast(0)
                    }, day.year, day.monthValue - 1, day.dayOfMonth).apply { datePicker.maxDate = System.currentTimeMillis() }.show()
                }.padding(vertical = 8.dp), style = Type.Title, align = TextAlign.Center,
            )
            SmallIcon(R.drawable.ic_forward, "Giorno successivo", color = if (daysBack > 0) Ink.Text else Ink.Faint) { if (daysBack > 0) daysBack-- }
        }
        val minutes = (hour * 12).roundToInt() * 5
        val time = LocalTime.of((minutes / 60).coerceAtMost(23), minutes % 60)
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Dalle", style = Type.Small, color = Ink.Muted)
            Txt(time.format(DateTimeFormatter.ofPattern("HH:mm")), Modifier.padding(start = 8.dp), style = Type.Number)
        }
        Slider(hour, "Ora di inizio", range = 0f..23.5f, ticks = 9) { hour = it }
        Segmented(SPEEDS.drop(1), speed, Modifier.padding(top = 8.dp)) { speed = it }
        Action("Avvia", Modifier.fillMaxWidth().padding(top = 14.dp), R.drawable.ic_play, if (mode is Mode.Archive) Tone.QUIET else Tone.PRIMARY) {
            val start = day.atTime(time).atZone(zone).toInstant().toEpochMilli()
            state.watch(Mode.Archive(start.coerceAtMost(System.currentTimeMillis() - 3_600_000), speed))
        }
    }
}

@Composable
private fun AlertLine(t: Long, priority: Int, title: String, message: String) = Row(Modifier.padding(vertical = 8.dp)) {
    Dot(if (priority == 1) Ink.Severe else if (priority == 2) Ink.Watch else Ink.Calm, Modifier.padding(top = 6.dp))
    Column(Modifier.weight(1f).padding(start = 11.dp)) {
        Txt(title, style = Type.Label)
        Txt(message, style = Type.Small, color = Ink.Muted)
    }
    Txt(Format.clock(t), Modifier.padding(start = 10.dp, top = 2.dp), style = Type.Tiny, color = Ink.Faint)
}

@Composable
private fun Report(state: HomeState, name: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var report by remember(name) { mutableStateOf<SessionReport?>(null) }
    var speed by rememberSaveable { mutableIntStateOf(20) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(name) { report = state.graph.library.report(name) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(PanelPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallIcon(R.drawable.ic_back, "Torna al diario", onClick = onBack)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Txt(report?.let { Format.dayClock(it.start) } ?: "Sessione", style = Type.Title)
                Txt(report?.let { Format.duration(it.durationS) } ?: "Leggo la sessione", style = Type.Small, color = Ink.Muted)
            }
            SmallIcon(R.drawable.ic_trash, "Elimina", color = if (confirm) Ink.Severe else Ink.Text) { confirm = !confirm }
        }
        if (confirm) Action("Elimina definitivamente", Modifier.fillMaxWidth().padding(top = 14.dp), tone = Tone.DANGER) {
            scope.launch {
                state.graph.library.delete(name)
                onBack()
            }
        }
        val data = report ?: return@Column
        Row(Modifier.padding(top = 22.dp), Arrangement.spacedBy(8.dp)) {
            Stat("Percorsi", Format.km(data.distanceKm), "km", Modifier.weight(1f))
            Stat("Celle viste", data.cellsSeen.toString(), "", Modifier.weight(1f))
            Stat("Fulmini", data.strikes.toString(), "", Modifier.weight(1f))
        }
        Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(8.dp)) {
            Stat("Gravità massima", data.maxSeverity.toString(), "", Modifier.weight(1f), Ink.severity(data.maxSeverity))
            Stat("Riflettività", data.maxDbz.roundToInt().toString(), "dBZ", Modifier.weight(1f))
            Stat("Fulmine vicino", data.nearestStrikeKm?.let(Format::km) ?: "–", if (data.nearestStrikeKm == null) "" else "km", Modifier.weight(1f))
        }
        if (data.supercells.isNotEmpty()) Notice("Possibili supercelle", data.supercells.joinToString { "cella $it" })
        Section("Rivedi sulla mappa")
        Segmented(SPEEDS, speed) { speed = it }
        Action("Avvia il replay", Modifier.fillMaxWidth().padding(top = 12.dp), R.drawable.ic_play) {
            state.watch(Mode.Replay(name, speed), data.track)
        }
        if (data.alerts.isNotEmpty()) {
            Section("Allarmi")
            for (alert in data.alerts) AlertLine(alert.t, alert.priority, alert.title, alert.message)
        }
    }
}
