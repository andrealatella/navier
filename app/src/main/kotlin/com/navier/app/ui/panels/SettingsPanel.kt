package com.navier.app.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.navier.app.BuildConfig
import com.navier.app.R
import com.navier.app.core.Basemap
import com.navier.app.core.Health
import com.navier.app.core.HealthState
import com.navier.app.core.Prefs
import com.navier.app.core.SourceId
import com.navier.app.device.Maps
import com.navier.app.device.OfflineArea
import com.navier.app.engine.RadarShader
import com.navier.app.geo.Geo
import com.navier.app.ui.Format
import com.navier.app.ui.HomeState
import com.navier.app.ui.kit.Action
import com.navier.app.ui.kit.Dot
import com.navier.app.ui.kit.Field
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Section
import com.navier.app.ui.kit.Segmented
import com.navier.app.ui.kit.Slider
import com.navier.app.ui.kit.SmallIcon
import com.navier.app.ui.kit.ToggleRow
import com.navier.app.ui.kit.Tone
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.tap
import kotlin.math.roundToInt

@Composable
fun LayersPanel(state: HomeState, prefs: Prefs) {
    val save = state.graph.prefs::update
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(PanelPadding)) {
        Txt("Livelli", style = Type.Display)
        Segmented(Basemap.entries.map { it to it.label }, prefs.basemap, Modifier.padding(top = 14.dp, bottom = 8.dp)) { base -> save { it.copy(basemap = base) } }
        ToggleRow("Radar", prefs.showRadar) { on -> save { it.copy(showRadar = on) } }
        if (prefs.showRadar) {
            Slider(prefs.radarOpacity, "Opacità del radar", range = 0.3f..1f) { value -> save { it.copy(radarOpacity = value) } }
            Spacer(
                Modifier.padding(top = 4.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(
                    Brush.horizontalGradient((40..255 step 12).map { Color(RadarShader.palette[it] or (0xFF shl 24)) }),
                ),
            )
            Row(Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 6.dp)) {
                Txt("10 dBZ, pioggia debole", Modifier.weight(1f), style = Type.Tiny, color = Ink.Faint)
                Txt("64 dBZ, grandine", style = Type.Tiny, color = Ink.Faint)
            }
        }
        ToggleRow("Fulmini", prefs.showStrikes, detail = "Ultimi 15 minuti, più chiari quelli recenti") { on -> save { it.copy(showStrikes = on) } }
        ToggleRow("Celle e traiettorie", prefs.showCells, detail = "Coni a 30 e 60 minuti") { on -> save { it.copy(showCells = on) } }
        ToggleRow("Allerte della Protezione Civile", prefs.showZones) { on -> save { it.copy(showZones = on) } }
    }
}

@Composable
fun SettingsPanel(state: HomeState, prefs: Prefs, health: Map<SourceId, Health>, manual: Boolean, voiceReady: Boolean) {
    val save = state.graph.prefs::update
    val links = LocalUriHandler.current
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(PanelPadding)) {
        Txt("Impostazioni", style = Type.Display)

        Section("Fonti")
        for ((id, source) in health) HealthRow(id, source)

        Section("Posizione")
        val located = state.graph.engine.world.collectAsStateWithLifecycle().value.user
        Txt(
            when {
                manual -> "Scelta a mano sulla mappa."
                located != null -> "GPS attivo."
                state.graph.location.permitted() -> "In attesa del GPS."
                else -> "Posizione non consentita."
            },
            color = Ink.Muted,
        )
        Txt("Tieni premuto sulla mappa per impostarla a mano.", style = Type.Small, color = Ink.Faint)
        if (manual) Action("Torna al GPS", Modifier.fillMaxWidth().padding(top = 12.dp), R.drawable.ic_locate, Tone.QUIET) { state.graph.useGps() }

        Section("Voce")
        ToggleRow("Allarmi a voce", prefs.voice, detail = if (voiceReady) null else "Installa una voce italiana nelle impostazioni di sistema") { on ->
            save { it.copy(voice = on) }
            if (!on) state.graph.speaker.hush()
        }
        if (prefs.voice) {
            Txt("Velocità", style = Type.Small, color = Ink.Muted)
            Slider(prefs.voiceRate, "Velocità della voce", range = 0.7f..1.5f) { value -> save { it.copy(voiceRate = (value * 20).roundToInt() / 20f) } }
            Action("Prova la voce", Modifier.fillMaxWidth(), R.drawable.ic_sound, Tone.QUIET) { state.graph.speaker.say("Gli allarmi di Navier suonano così.") }
        }

        Section("Co-pilota")
        Secret("Chiave Gemini", prefs.geminiKey) { key -> save { it.copy(geminiKey = key) } }
        Txt(
            "Ottieni una chiave gratuita", Modifier.tap("Apri Google AI Studio") { runCatching { links.openUri("https://aistudio.google.com/apikey") } }.padding(vertical = 12.dp),
            style = Type.Small, color = Ink.AccentSoft,
        )
        Line("Modello", prefs.geminiModel) { model -> save { it.copy(geminiModel = model) } }

        Section("Caccia")
        ToggleRow(
            "Resta attivo in background", prefs.background,
            detail = if (prefs.background) "Se chiudi l'app dalle recenti la caccia continua: si termina dalla notifica" else "Se chiudi l'app dalle recenti si ferma tutto",
        ) { on -> save { it.copy(background = on) } }

        Section("Google Maps")
        ToggleRow(
            "Cambia meta da solo", prefs.steerAlone,
            detail = when {
                !prefs.steerAlone -> "Ogni cambio aspetta il tuo tocco"
                !prefs.voice || !voiceReady -> "Serve la voce: finché è spenta confermi tu"
                else -> "Avvisa a voce e lascia 10 secondi per annullare"
            },
        ) { on -> save { it.copy(steerAlone = on) } }
        val context = LocalContext.current
        val beside = prefs.beside ?: remember { Maps.large(context) }
        Segmented(listOf(false to "Riquadro", true to "Fianco a fianco"), beside, Modifier.padding(top = 4.dp)) { value -> save { it.copy(beside = value) } }
        Txt(
            if (beside) "Navier e Maps si dividono lo schermo." else "Un riquadro sopra Maps con cella, fulmini e microfono.",
            Modifier.padding(top = 8.dp), style = Type.Small, color = Ink.Faint,
        )
        if (!beside && !Maps.canOverlay(context)) Action("Consenti il riquadro", Modifier.fillMaxWidth().padding(top = 12.dp), R.drawable.ic_open, Tone.QUIET) {
            runCatching { context.startActivity(Maps.overlaySettings(context)) }
        }

        Section("Percorsi")
        Secret("Chiave OpenRouteService, facoltativa", prefs.orsKey) { key -> save { it.copy(orsKey = key) } }
        Txt("Senza chiave viene usato il servizio pubblico OSRM.", Modifier.padding(top = 8.dp), style = Type.Small, color = Ink.Faint)

        Section("Radar")
        Segmented(listOf(30 to "30 min", 60 to "60 min", 90 to "90 min"), prefs.radarMinutes) { value -> save { it.copy(radarMinutes = value) } }
        Txt("Storia da scaricare all'avvio, circa ${prefs.radarMinutes / 10} MB.", Modifier.padding(top = 8.dp), style = Type.Small, color = Ink.Faint)

        Section("Mappe offline")
        Offline(state)

        Section("Aspetto")
        ToggleRow("Vetro liquido", prefs.liquidGlass, detail = "Disattivalo per pannelli opachi e minor consumo") { on -> save { it.copy(liquidGlass = on) } }

        Section("Informazioni")
        Txt(
            "Navier ${BuildConfig.VERSION_NAME}. Strumento amatoriale: non sostituisce i bollettini ufficiali. In emergenza chiama il 112.",
            style = Type.Small, color = Ink.Muted,
        )
        Txt(
            "Radar e allerte: Dipartimento della Protezione Civile. Radar di riserva: RainViewer. Fulmini: Blitzortung.org e contributori. " +
                "Modello: ItaliaMeteo ICON-2I con Open-Meteo. Previsione: PRETEMP. Percorsi: OSRM e OpenRouteService. " +
                "Mappe: © OpenStreetMap, OpenMapTiles, OpenFreeMap. Rilievo e quote: Mapzen. Satellite: Sentinel-2 cloudless di EOX, dati Copernicus 2016. " +
                "Carattere Outfit, licenza OFL. Icone Lucide, licenza ISC.",
            Modifier.padding(top = 10.dp), style = Type.Tiny, color = Ink.Faint,
        )
    }
}

@Composable
private fun HealthRow(id: SourceId, health: Health) {
    val color = when (health.state) {
        HealthState.OK -> Ink.Good
        HealthState.DEGRADED -> Ink.Strong
        HealthState.STARTING -> Ink.Calm
        HealthState.OFF -> Ink.Faint
    }
    val note = when (health.state) {
        HealthState.OK -> health.detail.ifEmpty { "Attiva" }
        HealthState.DEGRADED -> health.detail
        HealthState.STARTING -> "In avvio"
        HealthState.OFF -> health.detail.ifEmpty { "Non usata" }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(color)
        Txt(id.label, Modifier.weight(1f).padding(start = 12.dp), lines = 1)
        Txt(note, style = Type.Small, color = Ink.Muted, lines = 1)
    }
}

@Composable
private fun Secret(hint: String, value: String, onSave: (String) -> Unit) {
    var draft by remember(value) { mutableStateOf("") }
    if (value.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().background(Ink.Fill, RoundedCornerShape(18.dp)).padding(start = 17.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Txt("${hint.substringBefore(',')} salvata", Modifier.weight(1f), lines = 1)
            SmallIcon(R.drawable.ic_trash, "Rimuovi chiave") { onSave("") }
        }
        return
    }
    val commit = { if (draft.isNotBlank()) onSave(draft.trim()) }
    Field(
        draft, hint,
        options = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        actions = KeyboardActions(onDone = { commit() }),
        transform = PasswordVisualTransformation(),
        trailing = { if (draft.isNotBlank()) SmallIcon(R.drawable.ic_check, "Salva", onClick = commit) },
    ) { draft = it }
}

@Composable
private fun Line(hint: String, value: String, onSave: (String) -> Unit) {
    var draft by remember(value) { mutableStateOf(value) }
    val commit = { onSave(draft.trim()) }
    Field(
        draft, hint,
        options = KeyboardOptions(imeAction = ImeAction.Done),
        actions = KeyboardActions(onDone = { commit() }),
        trailing = { if (draft.trim() != value) SmallIcon(R.drawable.ic_check, "Salva", onClick = commit) },
    ) { draft = it }
}

@Composable
private fun Offline(state: HomeState) {
    val offline = state.graph.offline
    val areas by offline.state.collectAsStateWithLifecycle()
    val error by offline.error.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { offline.refresh() }
    Txt("Salva la zona inquadrata per usarla dove manca campo.", style = Type.Small, color = Ink.Muted)
    for (area in areas) OfflineRow(area) { offline.delete(area.id) }
    error?.let { Txt(it, Modifier.padding(top = 8.dp), style = Type.Small, color = Ink.Watch) }
    Action("Scarica questa zona", Modifier.fillMaxWidth().padding(top = 12.dp), R.drawable.ic_download, Tone.QUIET) {
        state.stage.visibleBounds()?.let { bounds ->
            val center = bounds.center
            val east = Geo.compass(Geo.bearing(com.navier.app.core.LonLat(12.5, 42.0), com.navier.app.core.LonLat(center.longitude, center.latitude)))
            offline.download("Zona $east, %.2f° %.2f°".format(java.util.Locale.ITALY, center.latitude, center.longitude), bounds)
        }
    }
}

@Composable
private fun OfflineRow(area: OfflineArea, onDelete: () -> Unit) = Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Txt(area.name, lines = 1)
        Txt(if (area.complete) Format.bytes(area.bytes) else "Scarico, ${(area.progress * 100).roundToInt()}%", style = Type.Small, color = Ink.Faint)
    }
    SmallIcon(R.drawable.ic_trash, "Elimina area", onClick = onDelete)
}
