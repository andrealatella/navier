package com.navier.app.route

import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.PositionSource
import com.navier.app.core.Route
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.ui.Format
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class Proposal(
    val route: Route,
    val title: String,
    val detail: String,
    val danger: Boolean,
    val auto: Boolean,
    val deadline: Long? = null,
)

data class Escort(val route: Route, val arrived: Boolean = false, val proposal: Proposal? = null)

object Steering {
    sealed interface Verdict {
        data object Keep : Verdict
        data object Trapped : Verdict
        data class Wait(val until: Long) : Verdict
        data class Change(val danger: Boolean) : Verdict
    }

    fun judge(now: Long, changedAt: Long, current: Route, next: Route, arrived: Boolean): Verdict {
        val open = changedAt + Config.STEER_INTERVAL_MS
        if (current.exposed) {
            val soon = (current.exposureAt ?: now) - Config.HAZARD_SOON_MS
            if (next.exposureMin > current.exposureMin / 2) return if (now < soon) Verdict.Wait(soon) else Verdict.Trapped
            val from = minOf(open, soon)
            return if (now < from) Verdict.Wait(from) else Verdict.Change(true)
        }
        if (next.exposed) return Verdict.Keep
        if (Geo.distanceKm(current.destination, next.destination) < Config.STEER_MOVE_KM) return Verdict.Keep
        if (!arrived && current.durationMin <= Config.STEER_FINAL_MIN) return Verdict.Keep
        return if (now < open) Verdict.Wait(open) else Verdict.Change(false)
    }
}

class Briefing(val title: String, val detail: String, val speech: String) {
    companion object {
        fun change(before: Cell?, after: Cell?, current: Route, next: Route, danger: Boolean, arrived: Boolean, late: Boolean = false): Briefing {
            val extra = (next.durationMin - current.durationMin).roundToInt()
            val total = next.durationMin.roundToInt()
            val time = when {
                arrived -> "${Format.spokenMinutes(total)} di strada"
                extra == 0 -> "stesso tempo"
                else -> "${Format.spokenMinutes(abs(extra))} in ${if (extra > 0) "più" else "meno"}"
            }
            val detail = when {
                arrived -> "Nuovo percorso, ${Format.minutes(next.durationMin)}"
                extra == 0 -> "Nuovo percorso, stesso tempo"
                else -> "Nuovo percorso, ${if (extra > 0) "+" else "−"}${Format.minutes(abs(extra).toDouble())}"
            }
            if (danger) {
                val names = current.crossedCells.joinToString(" e ")
                val where = if (names.isEmpty()) "nel temporale" else if (current.crossedCells.size == 1) "nella cella $names" else "nelle celle $names"
                val aim = if (next.exposed) "per ridurre il rischio" else "per evitarlo"
                return Briefing("Temporale sulla strada", detail, "Attenzione, la strada passa $where. Nuovo percorso $aim, $time.")
            }
            if (after == null) return Briefing("Nuovo percorso", detail, "Nuovo percorso, $time.")
            val (title, happened) = movement(before, after)
            val wider = if (next.vista?.chosen == true && current.vista?.chosen != true) " Ti porto in un punto con la vista più aperta." else ""
            return Briefing("Cella ${after.id} $title", detail, "La cella ${after.id} $happened, nuovo percorso, $time.$wider${if (late) " Arriveresti dopo la cella." else ""}")
        }

        private fun movement(before: Cell?, after: Cell): Pair<String, String> {
            val old = before?.motion?.takeIf { before.moving }
            val new = after.motion?.takeIf { after.moving }
            if (new == null) return "quasi ferma" to "si è quasi fermata"
            val heading = Geo.spoken(new.bearingDeg)
            return when {
                old == null -> "verso $heading" to "si sposta verso $heading"
                abs(Geo.signedDeviation(new.bearingDeg, old.bearingDeg)) >= Config.STEER_TURN_DEG -> "gira a $heading" to "ha girato a $heading"
                new.speedKmh >= old.speedKmh * 1.3 && new.speedKmh - old.speedKmh >= 8 -> "accelera" to "ha accelerato"
                new.speedKmh <= old.speedKmh * 0.7 && old.speedKmh - new.speedKmh >= 8 -> "rallenta" to "ha rallentato"
                else -> "verso $heading" to "prosegue verso $heading"
            }
        }
    }
}

class Pilot(
    private val scope: CoroutineScope,
    private val desk: RouteDesk,
    private val scout: Scout,
    private val world: StateFlow<World>,
    private val now: () -> Long,
    private val canSend: () -> Boolean,
    private val automatic: () -> Boolean,
    private val send: (Route) -> Unit,
    private val announce: suspend (String, Boolean) -> Unit,
    private val lane: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) {
    private val escortState = MutableStateFlow<Escort?>(null)
    val escort: StateFlow<Escort?> = escortState

    private var changedAt = 0L
    private var retryAt: Long? = null
    private var baseline: Cell? = null
    private var refused: Pair<Long, Set<Int>>? = null
    private var warnedAt: Long? = null
    private var missing = 0
    private var countdown: Job? = null
    private val nudges = MutableStateFlow(0)

    fun start() {
        scope.launch(lane) { follow() }
        scope.launch(lane) { world.map { it.user?.point }.distinctUntilChanged().collect { if (it != null) moved(it) } }
    }

    fun depart(route: Route) {
        scope.launch(lane) { engage(route) }
    }

    fun release() {
        scope.launch(lane) {
            countdown?.cancel()
            escortState.value = null
            retryAt = null
        }
    }

    fun accept(sent: Boolean = false) {
        scope.launch(lane) {
            val proposal = escortState.value?.proposal ?: return@launch
            countdown?.cancel()
            commit(proposal, sent)
        }
    }

    fun refuse() {
        scope.launch(lane) {
            val escort = escortState.value ?: return@launch
            if (escort.proposal == null) return@launch
            countdown?.cancel()
            changedAt = now()
            refused = now() to escort.route.crossedCells.toSet()
            escortState.value = escort.copy(proposal = null)
        }
    }

    private fun engage(route: Route) {
        countdown?.cancel()
        changedAt = now()
        refused = null
        missing = 0
        baseline = world.value.cell(route.cellId)
        escortState.value = Escort(route)
    }

    private fun commit(proposal: Proposal, sent: Boolean = false) {
        if (!sent) send(proposal.route)
        engage(proposal.route)
        desk.goal?.let { desk.show(it, proposal.route) }
    }

    private suspend fun follow() {
        var seen: Long? = null
        var nudged = 0
        while (true) {
            val wake = suspend { combine(world.map { it.radarAt }, nudges) { radar, nudge -> radar != null && radar != seen || nudge != nudged }.first { it } }
            val due = retryAt
            if (due == null) wake() else withTimeoutOrNull((due - now()).coerceAtLeast(0)) { wake() }
            nudged = nudges.value
            val arrival = world.value.radarAt
            val isNew = arrival != seen
            seen = arrival
            retryAt = null
            if (desk.goal == null) continue
            val done = if (escortState.value == null) desk.refresh() else attempt { review(isNew) } != null
            if (!done) retryAt = now() + Config.STEER_RETRY_MS
        }
    }

    private suspend fun review(isNew: Boolean) {
        val goal = desk.goal ?: return
        val escort = escortState.value ?: return
        if (escort.proposal?.deadline != null || countdown?.isActive == true) return
        val snapshot = world.value
        val user = snapshot.user ?: return
        if (user.source == PositionSource.GPS && now() - user.t > Config.POSITION_STALE_MS) error("posizione vecchia")
        val cell = snapshot.cell(goal.cellId)
        if (isNew) lookFor(goal, cell)

        val current = scout.recheck(escort.route, goal, snapshot, now())
        val travel = if (escort.arrived) 0.0 else current.durationMin
        val target = if (goal.cellId != null && cell == null) Goal(point = escort.route.destination) else goal
        val next = scout.plan(target, snapshot, now(), travel).copy(cellId = goal.cellId)
        val latest = escortState.value ?: return
        if (desk.goal !== goal || latest.route.destination != escort.route.destination || latest.route.via != escort.route.via) return
        desk.show(goal, current)
        escortState.value = latest.copy(route = current)

        when (val verdict = Steering.judge(now(), changedAt, current, next, latest.arrived)) {
            Steering.Verdict.Keep -> withdraw()
            is Steering.Verdict.Wait -> {
                withdraw()
                retryAt = verdict.until
            }
            Steering.Verdict.Trapped -> {
                withdraw()
                warn(current)
            }
            is Steering.Verdict.Change -> propose(goal, cell, current, next, verdict.danger, latest.arrived)
        }
    }

    private fun withdraw() = escortState.update { it?.copy(proposal = null) }

    private suspend fun lookFor(goal: Goal, cell: Cell?) {
        if (goal.cellId == null || cell != null) {
            missing = 0
            return
        }
        if (++missing == Config.STEER_LOST_RADARS) announce("La cella ${goal.cellId} non è più sul radar. Maps resta sulla meta attuale.", false)
    }

    private suspend fun warn(current: Route) {
        if (warnedAt?.let { now() - it < Config.STEER_INTERVAL_MS } == true) return
        warnedAt = now()
        val where = if (current.crossedCells.size == 1) "nella cella ${current.crossedCells.single()}" else "in un temporale"
        announce("Attenzione, la strada passa $where e non trovo un giro sicuro. Valuta di fermarti al riparo.", true)
    }

    private fun propose(goal: Goal, cell: Cell?, current: Route, next: Route, danger: Boolean, arrived: Boolean) {
        val declined = refused?.takeIf { (at, _) -> now() - at < Config.STEER_INTERVAL_MS }?.second
        if (danger && declined?.containsAll(current.crossedCells) == true) return
        val briefing = Briefing.change(baseline, cell, current, next, danger, arrived, next.late(now()))
        val auto = automatic() && canSend() && (goal.intercept || goal.cellId == null)
        val known = escortState.value?.proposal
        val proposal = Proposal(next, briefing.title, briefing.detail, danger, auto)
        escortState.update { it?.copy(proposal = proposal) }
        if (known != null && !known.auto && !auto && known.danger == danger) return
        countdown = scope.launch(lane) {
            announce(if (auto) briefing.speech else "${briefing.speech} Tocca per confermare.", danger)
            if (!auto) return@launch
            escortState.update { it?.copy(proposal = proposal.copy(deadline = now() + Config.STEER_CANCEL_MS)) }
            delay(Config.STEER_CANCEL_MS)
            countdown = null
            commit(proposal)
        }
    }

    private fun moved(here: LonLat) {
        val escort = escortState.value ?: return
        if (!escort.arrived && Geo.distanceKm(here, escort.route.destination) <= Config.STEER_ARRIVED_KM) {
            escortState.value = escort.copy(arrived = true)
            return
        }
        val via = escort.route.via ?: return
        if (Geo.distanceKm(here, via) > Config.STEER_HANDOFF_KM || !canSend()) return
        val direct = escort.route.copy(via = null)
        send(direct)
        escortState.value = escort.copy(route = direct)
        nudges.value++
    }

    private suspend fun <T : Any> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
