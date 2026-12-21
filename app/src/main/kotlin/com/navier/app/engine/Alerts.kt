package com.navier.app.engine

import com.navier.app.core.Alert
import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.HydroLevel
import com.navier.app.core.LonLat
import com.navier.app.core.World
import com.navier.app.geo.Geo
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

data class Draft(
    val priority: Int,
    val title: String,
    val message: String,
    val speech: String,
    val at: LonLat? = null,
)

abstract class Rule(val id: String) {
    abstract fun activate(world: World): Draft?
    open fun persist(world: World): Draft? = activate(world)

    protected fun within(world: World, cell: Cell, limitKm: Double): Boolean {
        val user = world.user ?: return true
        return Geo.distanceKm(user.point, cell.center) <= limitKm
    }

    protected fun overhead(world: World, cell: Cell, limitKm: Double): Boolean {
        val user = world.user ?: return false
        return cell.edgeKm(user.point) <= limitKm
    }
}

class LightningNear : Rule("LIGHTNING_NEAR") {
    override fun activate(world: World) = draft(world, Config.LIGHTNING_NEAR_KM)
    override fun persist(world: World) = draft(world, Config.LIGHTNING_NEAR_OFF_KM)

    private fun draft(world: World, limit: Double): Draft? {
        val distance = world.nearestStrikeKm ?: return null
        if (distance > limit) return null
        return Draft(
            priority = 1,
            title = "Fulmini nelle vicinanze",
            message = "Fulmini a circa ${distance.roundToInt()} km. Resta in auto, non sostare sotto alberi o tralicci.",
            speech = "Fulmini nelle vicinanze. Resta in auto.",
            at = world.user?.point,
        )
    }
}

class CellOverhead : Rule("CELL_OVERHEAD") {
    override fun activate(world: World) = draft(world, Config.CELL_INBOUND_SEV, Config.CELL_OVERHEAD_KM)
    override fun persist(world: World) = draft(world, Config.CELL_INBOUND_OFF_SEV, Config.CELL_OVERHEAD_OFF_KM)

    private fun draft(world: World, severity: Int, limit: Double): Draft? {
        val cell = world.cells
            .filter { (it.severity >= severity || (it.sriMmh ?: 0.0) >= Config.FLASH_FLOOD_SRI) && overhead(world, it, limit) }
            .maxByOrNull { it.severity } ?: return null
        return Draft(
            priority = 1,
            title = "Cella ${cell.id} sopra di te",
            message = "Sei dentro la cella ${cell.id} o al suo margine (${cell.maxDbz.roundToInt()} dBZ). " +
                "Mettiti al riparo in un edificio o resta in auto, lontano da alberi, tralicci e corsi d'acqua.",
            speech = "La cella ${cell.id} è sopra di te. Mettiti al riparo.",
            at = cell.center,
        )
    }
}

class CellInbound : Rule("CELL_INBOUND") {
    override fun activate(world: World) = draft(world, Config.CELL_INBOUND_SEV, Config.CELL_INBOUND_ETA_MIN)
    override fun persist(world: World) = draft(world, Config.CELL_INBOUND_OFF_SEV, Config.CELL_INBOUND_ETA_MIN * 1.3)

    private fun draft(world: World, severity: Int, limit: Double): Draft? {
        val cell = world.cells
            .filter { (it.severity >= severity || (it.sriMmh ?: 0.0) >= Config.FLASH_FLOOD_SRI) && it.etaMin != null && it.etaMin <= limit }
            .filterNot { (it.severity >= Config.CELL_INBOUND_SEV || (it.sriMmh ?: 0.0) >= Config.FLASH_FLOOD_SRI) && overhead(world, it, Config.CELL_OVERHEAD_KM) }
            .maxByOrNull { it.severity } ?: return null
        val minutes = (cell.etaMin ?: 0.0).roundToInt()
        val away = escapeBearing(world, cell)
        return Draft(
            priority = 1,
            title = "Cella ${cell.id} in arrivo",
            message = "La cella ${cell.id} è in rotta su di te, arrivo stimato $minutes minuti. " +
                "Valuta di spostarti verso ${away?.let(Geo::compass) ?: "un lato riparato"}, fuori dalla traiettoria.",
            speech = "Cella ${cell.id} in arrivo tra $minutes minuti. " +
                "Spostati verso ${away?.let(Geo::spoken) ?: "un lato riparato"}.",
            at = cell.center,
        )
    }

    private class Escape(
        val bearing: Double,
        val exitKm: Double,
        val clearanceKm: Double,
        val inflow: Boolean,
        val align: Double,
    ) {
        val clear get() = clearanceKm >= Config.ESCAPE_CLEAR_KM
    }

    internal fun escapeBearing(world: World, cell: Cell): Double? {
        val motion = cell.motion ?: return null
        val user = world.user ?: return normalize(motion.bearingDeg + 90 * (cell.preferredFlank ?: 1))
        val others = world.cells.filter {
            it.id != cell.id && (it.severity >= Config.HAZARD_SEV || it.maxDbz >= Config.HAZARD_DBZ)
        }
        val lateral = cell.lateralKm(user.point)
        val inflow = cell.preferredFlank
        val heading = user.headingDeg?.takeIf { (user.speedKmh ?: 0.0) >= ESCAPE_MOVING_KMH }

        fun option(side: Int): Escape {
            val bearing = normalize(motion.bearingDeg + 90 * side)
            val exitKm = (cell.reachKm(bearing) + side * lateral).coerceAtLeast(0.0)
            val clearance = clearanceKm(user.point, bearing, exitKm, others, world.t)
            val align = heading?.let { cos(Geo.rad(Geo.signedDeviation(it, bearing))) } ?: 0.0
            return Escape(bearing, exitKm, clearance, inflow == side, align)
        }

        val left = option(-1)
        val right = option(1)
        val chosen = when {
            left.clear != right.clear -> if (left.clear) left else right
            !left.clear && abs(left.clearanceKm - right.clearanceKm) >= ESCAPE_TIE_KM ->
                if (left.clearanceKm > right.clearanceKm) left else right
            abs(left.exitKm - right.exitKm) >= ESCAPE_TIE_KM ->
                if (left.exitKm < right.exitKm) left else right
            left.inflow != right.inflow -> if (left.inflow) left else right
            abs(left.align - right.align) >= ESCAPE_HEADING_MARGIN ->
                if (left.align > right.align) left else right
            left.exitKm != right.exitKm -> if (left.exitKm < right.exitKm) left else right
            else -> right
        }
        return chosen.bearing
    }

    private fun clearanceKm(start: LonLat, bearing: Double, exitKm: Double, others: List<Cell>, now: Long): Double {
        if (others.isEmpty()) return Double.MAX_VALUE
        val runKm = max(exitKm + Config.ESCAPE_CLEAR_KM, ESCAPE_MIN_KM).coerceAtMost(ESCAPE_MAX_KM)
        var worst = Double.MAX_VALUE
        fun probe(point: LonLat, at: Long) {
            for (other in others) {
                val seen = other.motion?.let { Geo.destination(point, it.bearingDeg + 180, other.driftKm(at)) } ?: point
                val gap = other.gapKm(seen)
                if (gap < worst) worst = gap
            }
        }
        var d = ESCAPE_STEP_KM
        while (d < runKm) {
            probe(Geo.destination(start, bearing, d), now + (d * 60_000).toLong())
            d += ESCAPE_STEP_KM
        }
        val end = Geo.destination(start, bearing, runKm)
        for (extraMin in listOf(0.0, 5.0, 10.0)) {
            probe(end, now + ((runKm + extraMin) * 60_000).toLong())
        }
        return worst
    }

    private fun normalize(deg: Double) = ((deg % 360.0) + 360.0) % 360.0

    private companion object {
        const val ESCAPE_STEP_KM = 3.0
        const val ESCAPE_MIN_KM = 12.0
        const val ESCAPE_MAX_KM = 25.0
        const val ESCAPE_TIE_KM = 2.0
        const val ESCAPE_MOVING_KMH = 10.0
        const val ESCAPE_HEADING_MARGIN = 0.25
    }
}

class HailRisk : Rule("HAIL_RISK") {
    override fun activate(world: World): Draft? {
        if (world.user == null) return null
        val cell = world.cells
            .filter { it.maxDbz >= Config.HAIL_DBZ_P2 && confirmed(world, it) && threatens(world, it) }
            .maxByOrNull { it.maxDbz } ?: return null
        val poh = cell.poh?.let { ", POH ${(it * 100).roundToInt()}%" }.orEmpty()
        return Draft(
            priority = if (cell.maxDbz >= Config.HAIL_DBZ_P1) 1 else 2,
            title = "Rischio grandine cella ${cell.id}",
            message = "Rischio grandine grossa nella cella ${cell.id} (${cell.maxDbz.roundToInt()} dBZ$poh). " +
                "Mantieniti ad almeno 5-10 km dal nucleo e fuori dalla sua traiettoria.",
            speech = "Rischio grandine nella cella ${cell.id}. Tieniti lontano dal nucleo.",
            at = cell.center,
        )
    }

    private fun threatens(world: World, cell: Cell) =
        within(world, cell, Config.HAIL_ZONE_KM) || overhead(world, cell, Config.CELL_OVERHEAD_OFF_KM)

    private fun confirmed(world: World, cell: Cell): Boolean {
        val cape = cell.cape ?: world.cape
        return cell.jump ||
            (cape != null && cape > Config.HAIL_CAPE_MIN) ||
            (cell.poh != null && cell.poh >= Config.HAIL_POH_MIN)
    }
}

class FlashFlood : Rule("FLASH_FLOOD") {
    override fun activate(world: World): Draft? {
        val rain = world.sriMmh != null && world.sriMmh >= Config.FLASH_FLOOD_SRI
        val official = world.hydroLevel == HydroLevel.ORANGE || world.hydroLevel == HydroLevel.RED
        if (!rain && !official) return null
        return Draft(
            priority = 1,
            title = "Rischio nubifragio",
            message = "Rischio nubifragio e allagamenti in zona. Evita sottopassi e guadi, " +
                "non attraversare acqua sulla strada.",
            speech = "Rischio nubifragio. Evita sottopassi e strade allagate.",
            at = world.user?.point,
        )
    }
}

class LightningJump : Rule("LIGHTNING_JUMP") {
    override fun activate(world: World): Draft? {
        val cell = world.cells.firstOrNull { it.jump && within(world, it, Config.JUMP_RANGE_KM) } ?: return null
        return Draft(
            priority = 2,
            title = "Cella ${cell.id} in intensificazione",
            message = "La cella ${cell.id} si sta intensificando rapidamente: tasso di fulminazione raddoppiato.",
            speech = "La cella ${cell.id} si sta intensificando rapidamente.",
            at = cell.center,
        )
    }
}

class DataStale : Rule("DATA_STALE") {
    private var radarStale = false

    override fun activate(world: World) = draft(world)
    override fun persist(world: World) = draft(world)

    private fun draft(world: World): Draft? {
        val radarAge = world.radarAgeS
        radarStale = when {
            radarAge == null -> false
            radarStale -> radarAge > Config.STALE_RADAR_OFF_S
            else -> radarAge > Config.STALE_RADAR_S
        }
        val stale = buildList {
            if (radarStale && radarAge != null) add("radar" to (radarAge / 60).roundToInt())
            world.lightningAgeS?.takeIf { it > Config.STALE_LIGHTNING_S }?.let { add("fulmini" to (it / 60).roundToInt()) }
        }
        if (stale.isEmpty()) return null
        val shown = stale.joinToString(" e ") { "${it.first} ${it.second} min" }
        val spoken = stale.joinToString(" e ") { "${it.first} da ${it.second} minuti" }
        return Draft(
            priority = 2,
            title = "Dati non aggiornati",
            message = "Attenzione: dati vecchi ($shown). La mappa potrebbe non riflettere la situazione reale.",
            speech = "Attenzione, dati non aggiornati: $spoken.",
        )
    }
}

class NewStrongCell : Rule("NEW_STRONG_CELL") {
    private val announced = HashSet<Int>()

    override fun activate(world: World): Draft? {
        announced.retainAll(world.cells.map { it.id }.toSet())
        val user = world.user?.point
        val cell = world.cells.firstOrNull {
            it.id !in announced && it.severity >= Config.NEW_STRONG_SEV && within(world, it, Config.NEW_STRONG_KM) && relevant(it, user)
        } ?: return null
        announced += cell.id
        return Draft(
            priority = 3,
            title = "Nuova cella forte ${cell.id}",
            message = "Nuova cella ${cell.id} con severità ${cell.severity} (${cell.maxDbz.roundToInt()} dBZ).",
            speech = "Nuova cella forte, la ${cell.id}.",
            at = cell.center,
        )
    }

    private fun relevant(cell: Cell, user: LonLat?): Boolean {
        if (user == null || !cell.moving) return true
        if (Geo.distanceKm(user, cell.center) <= Config.NEW_STRONG_NEAR_KM) return true
        return cell.alongKm(user) >= 0.0
    }

    override fun persist(world: World): Draft? = null
}

class CellWeakening : Rule("CELL_WEAKENING") {
    override fun activate(world: World): Draft? {
        val drop = world.targetDrop ?: return null
        if (world.targetId == null || drop < Config.WEAKENING_DROP) return null
        val other = world.cell(world.targetId)?.let { target ->
            world.cells.filter { it.id != target.id }.maxByOrNull { it.severity }
        }
        val hint = other?.let { " Guarda la cella ${it.id}." }.orEmpty()
        return Draft(
            priority = 3,
            title = "Il target si sta indebolendo",
            message = "La cella target sta perdendo intensità.$hint",
            speech = "Il target sta morendo.$hint",
        )
    }
}

class AlertEngine(private val rules: List<Rule> = defaults()) {
    private class State(var alert: Alert? = null, var lastFired: Long? = null)

    data class Outcome(val active: List<Alert>, val fired: List<Alert>)

    private val states = rules.associate { it.id to State() }
    private var sequence = 0

    fun evaluate(world: World, now: Long): Outcome {
        val fired = ArrayList<Alert>()
        for (rule in rules) {
            val state = states.getValue(rule.id)
            val current = state.alert
            if (current != null) {
                state.alert = rule.persist(world)?.let { draft ->
                    current.copy(
                        priority = draft.priority,
                        title = draft.title,
                        message = draft.message,
                        speech = draft.speech,
                        at = draft.at,
                    )
                }
                continue
            }
            val last = state.lastFired
            if (last != null && (now - last) / 1000.0 < Config.ALERT_COOLDOWN_S) continue
            val draft = rule.activate(world) ?: continue
            val alert = Alert(
                id = "${rule.id}:${++sequence}:$now",
                rule = rule.id,
                priority = draft.priority,
                title = draft.title,
                message = draft.message,
                speech = draft.speech,
                at = draft.at,
                created = now,
            )
            state.alert = alert
            state.lastFired = now
            fired += alert
        }
        return Outcome(states.values.mapNotNull { it.alert }.sortedBy { it.priority }, fired)
    }

    companion object {
        fun defaults() = listOf(
            LightningNear(), CellOverhead(), CellInbound(), HailRisk(), FlashFlood(),
            LightningJump(), DataStale(), NewStrongCell(), CellWeakening(),
        )
    }
}
