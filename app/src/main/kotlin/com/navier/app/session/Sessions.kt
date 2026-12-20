package com.navier.app.session

import com.navier.app.core.ChatMessage
import com.navier.app.core.ChatRole
import com.navier.app.core.LonLat
import com.navier.app.core.Strike
import com.navier.app.core.World
import com.navier.app.engine.Clock
import com.navier.app.engine.GridFrame
import com.navier.app.engine.RadarFrame
import com.navier.app.geo.Geo
import com.navier.app.source.Net
import java.io.BufferedWriter
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface SessionEvent {
    val t: Long
}

@Serializable
@SerialName("world")
data class WorldEvent(override val t: Long, val world: World) : SessionEvent

@Serializable
@SerialName("strikes")
data class StrikesEvent(override val t: Long, val strikes: List<Strike>) : SessionEvent

@Serializable
@SerialName("frame")
data class FrameEvent(override val t: Long, val frame: Long) : SessionEvent

@Serializable
@SerialName("chat")
data class ChatEvent(override val t: Long, val message: ChatMessage) : SessionEvent

data class RecordingState(val session: String, val since: Long, val bytes: Long)

object FrameFile {
    fun write(file: File, frame: RadarFrame) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeLong(frame.t)
            out.writeInt(frame.grid.width)
            out.writeInt(frame.grid.height)
            out.writeDouble(frame.grid.left)
            out.writeDouble(frame.grid.top)
            out.writeDouble(frame.grid.pixel)
            out.writeDouble(frame.maxDbz)
            out.writeInt(frame.strongPixels)
            DeflaterOutputStream(out, Deflater(Deflater.BEST_SPEED)).apply {
                write(frame.shade)
                finish()
            }
        }
    }

    fun read(file: File): RadarFrame = DataInputStream(file.inputStream().buffered()).use { input ->
        val t = input.readLong()
        val width = input.readInt()
        val height = input.readInt()
        val grid = GridFrame(width, height, input.readDouble(), input.readDouble(), input.readDouble())
        val maxDbz = input.readDouble()
        val strong = input.readInt()
        val shade = ByteArray(width * height)
        DataInputStream(InflaterInputStream(input)).readFully(shade)
        RadarFrame(t, grid, shade, maxDbz, strong)
    }
}

class Recorder(private val scope: CoroutineScope, private val root: File) {
    private val recording = MutableStateFlow<RecordingState?>(null)
    val state: StateFlow<RecordingState?> = recording

    private val lane = Dispatchers.IO.limitedParallelism(1)
    private var writer: BufferedWriter? = null
    private var folder: File? = null
    private val savedFrames = HashSet<Long>()

    fun start(now: Long, frames: List<RadarFrame>) {
        scope.launch(lane) {
            if (writer != null) return@launch
            val name = "session_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(now))
            val dir = File(root, name)
            try {
                File(dir, "frames").mkdirs()
                folder = dir
                writer = File(dir, EVENTS).bufferedWriter()
                savedFrames.clear()
                recording.value = RecordingState(name, now, 0)
                frames.forEach { save(now, it) }
            } catch (_: IOException) {
                close()
            }
        }
    }

    fun stop() {
        scope.launch(lane) { close() }
    }

    private fun close() {
        runCatching { writer?.close() }
        writer = null
        folder?.takeIf { File(it, EVENTS).length() == 0L }?.deleteRecursively()
        folder = null
        recording.value = null
    }

    fun world(now: Long, world: World) = append { WorldEvent(now, world) }

    fun strikes(now: Long, strikes: List<Strike>) = append { StrikesEvent(now, strikes) }

    fun chat(now: Long, message: ChatMessage) = append { ChatEvent(now, message) }

    fun frame(now: Long, frame: RadarFrame) {
        if (recording.value == null) return
        scope.launch(lane) { save(now, frame) }
    }

    private fun save(now: Long, frame: RadarFrame) {
        val dir = folder ?: return
        if (!savedFrames.add(frame.t)) return
        val file = File(dir, "frames/${frame.t}.bin")
        try {
            FrameFile.write(file, frame)
            write(FrameEvent(now, frame.t), file.length())
        } catch (_: IOException) {
            savedFrames.remove(frame.t)
            file.delete()
            close()
        }
    }

    private fun append(event: () -> SessionEvent) {
        if (recording.value == null) return
        scope.launch(lane) { write(event(), 0) }
    }

    private fun write(event: SessionEvent, extra: Long) {
        val out = writer ?: return
        try {
            val line = Net.json.encodeToString(SessionEvent.serializer(), event)
            out.write(line)
            out.newLine()
            out.flush()
            recording.value = recording.value?.let { it.copy(bytes = it.bytes + line.length + 1 + extra) }
        } catch (_: IOException) {
            close()
        }
    }

    internal companion object {
        const val EVENTS = "events.jsonl"
    }
}

data class SessionInfo(val name: String, val start: Long, val bytes: Long)

@Serializable
data class AlertEntry(val t: Long, val priority: Int, val title: String, val message: String)

data class SessionReport(
    val name: String,
    val start: Long,
    val durationS: Long,
    val distanceKm: Double,
    val cellsSeen: Int,
    val peakCells: Int,
    val maxDbz: Double,
    val maxDbzCell: Int?,
    val maxSeverity: Int,
    val strikes: Int,
    val nearestStrikeKm: Double?,
    val supercells: List<Int>,
    val copilotReplies: Int,
    val alerts: List<AlertEntry>,
    val track: List<LonLat>,
)

class SessionLibrary(private val root: File) {
    suspend fun list(): List<SessionInfo> = withContext(Dispatchers.IO) {
        root.listFiles().orEmpty()
            .filter { File(it, Recorder.EVENTS).length() > 0 }
            .map { dir -> SessionInfo(dir.name, startOf(dir), dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }) }
            .sortedByDescending { it.start }
    }

    suspend fun delete(name: String) {
        withContext(Dispatchers.IO) { folder(name).deleteRecursively() }
    }

    fun folder(name: String) = File(root, File(name).name)

    private fun startOf(dir: File): Long = runCatching {
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).parse(dir.name.removePrefix("session_"))?.time
    }.getOrNull() ?: dir.lastModified()

    fun events(name: String): Sequence<SessionEvent> = sequence {
        File(folder(name), Recorder.EVENTS).bufferedReader().use { reader ->
            for (line in reader.lineSequence()) {
                val event = runCatching { Net.json.decodeFromString(SessionEvent.serializer(), line) }.getOrNull()
                if (event != null) yield(event)
            }
        }
    }

    suspend fun report(name: String): SessionReport = withContext(Dispatchers.IO) {
        ReportBuilder.build(name, events(name))
    }
}

object ReportBuilder {
    fun build(name: String, events: Sequence<SessionEvent>): SessionReport {
        var first: Long? = null
        var last = 0L
        var distance = 0.0
        val seen = HashSet<Int>()
        val supercells = sortedSetOf<Int>()
        var peak = 0
        var maxDbz = 0.0
        var maxCell: Int? = null
        var maxSeverity = 0
        var strikes = 0
        var nearest: Double? = null
        var replies = 0
        var here: LonLat? = null
        val track = ArrayList<LonLat>()
        val alerts = LinkedHashMap<String, AlertEntry>()
        for (event in events) {
            if (first == null) first = event.t
            last = maxOf(last, event.t)
            when (event) {
                is WorldEvent -> {
                    val world = event.world
                    peak = maxOf(peak, world.cells.size)
                    for (cell in world.cells) {
                        seen += cell.id
                        if (cell.supercell) supercells += cell.id
                        maxSeverity = maxOf(maxSeverity, cell.severity)
                        if (cell.maxDbz > maxDbz) {
                            maxDbz = cell.maxDbz
                            maxCell = cell.id
                        }
                    }
                    world.user?.point?.let { point ->
                        val step = here?.let { Geo.distanceKm(it, point) }
                        if (step == null || step >= 0.02) {
                            if (step != null && step <= 20.0) distance += step
                            track += point
                            here = point
                        }
                    }
                    for (alert in world.alerts) {
                        alerts.getOrPut(alert.id) { AlertEntry(event.t, alert.priority, alert.title, alert.message) }
                    }
                }
                is StrikesEvent -> {
                    strikes += event.strikes.size
                    here?.let { point ->
                        for (strike in event.strikes) {
                            val d = Geo.distanceKm(point, LonLat(strike.lon, strike.lat))
                            if (d < (nearest ?: Double.MAX_VALUE)) nearest = d
                        }
                    }
                }
                is ChatEvent -> if (event.message.role == ChatRole.ASSISTANT) replies++
                is FrameEvent -> Unit
            }
        }
        return SessionReport(
            name = name,
            start = first ?: 0,
            durationS = (last - (first ?: last)) / 1000,
            distanceKm = distance,
            cellsSeen = seen.size,
            peakCells = peak,
            maxDbz = maxDbz,
            maxDbzCell = maxCell,
            maxSeverity = maxSeverity,
            strikes = strikes,
            nearestStrikeKm = nearest,
            supercells = supercells.toList(),
            copilotReplies = replies,
            alerts = alerts.values.toList(),
            track = track,
        )
    }
}

class Playback(private val library: SessionLibrary) {
    suspend fun run(
        session: String,
        speed: Int,
        clock: Clock,
        onWorld: (World) -> Unit,
        onFrames: (List<RadarFrame>) -> Unit,
        onStrikes: (List<Strike>) -> Unit,
        onRestart: () -> Unit,
    ) = withContext(Dispatchers.IO) {
        while (true) {
            onRestart()
            var started = false
            val frames = ArrayList<RadarFrame>()
            for (event in library.events(session)) {
                if (!started) {
                    clock.play(event.t, speed)
                    started = true
                }
                val wait = (event.t - clock.now()) / speed
                if (wait > 0) delay(wait)
                when (event) {
                    is WorldEvent -> onWorld(event.world)
                    is StrikesEvent -> onStrikes(event.strikes)
                    is FrameEvent -> {
                        val file = File(library.folder(session), "frames/${event.frame}.bin")
                        runCatching { FrameFile.read(file) }.onSuccess { frame ->
                            frames += frame
                            while (frames.size > 18) frames.removeAt(0)
                            onFrames(frames.sortedBy { it.t })
                        }
                    }
                    is ChatEvent -> Unit
                }
            }
            if (!started) return@withContext
            delay(1_500)
        }
    }
}
