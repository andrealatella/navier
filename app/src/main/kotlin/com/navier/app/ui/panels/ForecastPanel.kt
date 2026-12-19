package com.navier.app.ui.panels

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.navier.app.R
import com.navier.app.core.HydroLevel
import com.navier.app.core.Prefs
import com.navier.app.core.World
import com.navier.app.source.Bulletin
import com.navier.app.source.MeteoField
import com.navier.app.source.MeteoGrid
import com.navier.app.source.OutlookMap
import com.navier.app.source.OutlookSource
import com.navier.app.ui.Format
import com.navier.app.ui.HomeState
import com.navier.app.ui.kit.Action
import com.navier.app.ui.kit.Dot
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Section
import com.navier.app.ui.kit.Segmented
import com.navier.app.ui.kit.Slider
import com.navier.app.ui.kit.Stat
import com.navier.app.ui.kit.Tile
import com.navier.app.ui.kit.ToggleRow
import com.navier.app.ui.kit.Tone
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.tap
import com.navier.app.ui.map.MeteoScale
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ForecastPanel(state: HomeState, world: World, prefs: Prefs, meteo: MeteoGrid?, bulletin: Bulletin?, outlook: OutlookMap?) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(PanelPadding)) {
        Txt("Previsione", style = Type.Display)
        Segmented(
            listOf<Pair<MeteoField?, String>>(null to "Nessuna", MeteoField.CAPE to "Energia", MeteoField.SHEAR to "Shear"),
            state.field, Modifier.padding(top = 14.dp),
        ) { state.field = it }
        Environment(state, world, meteo)

        Section("Allerte della Protezione Civile")
        Alerts(bulletin)
        ToggleRow("Mostra le zone sulla mappa", prefs.showZones, Modifier.padding(top = 4.dp)) { on ->
            state.graph.prefs.update { it.copy(showZones = on) }
        }

        Section("Bollettino PRETEMP")
        Outlook(outlook)
    }
}

@Composable
private fun Environment(state: HomeState, world: World, meteo: MeteoGrid?) {
    val field = state.field
    if (field == null) {
        Txt(
            "Scegli cosa vedere sulla mappa: l'energia disponibile per i temporali (CAPE) o la variazione del vento con la quota (shear).",
            Modifier.padding(top = 14.dp), style = Type.Small, color = Ink.Muted,
        )
        if (world.cape != null || world.shearMs != null) Row(Modifier.padding(top = 18.dp)) {
            Stat("CAPE da te, ora", world.cape?.roundToInt()?.toString() ?: "–", "J/kg", Modifier.weight(1f))
            Stat("Shear da te, ora", world.shearMs?.roundToInt()?.toString() ?: "–", "m/s", Modifier.weight(1f))
        }
        return
    }
    if (meteo == null) {
        Txt("Il modello non è ancora arrivato.", Modifier.padding(top = 14.dp), color = Ink.Muted)
        return
    }
    val first = meteo.hourIndex(System.currentTimeMillis())
    LaunchedEffect(meteo, field) { if (state.hour < first) state.hour = first }
    val hour = state.hour.coerceIn(first, meteo.times.lastIndex)
    Tile(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Txt(Format.dayClock(meteo.times[hour]), style = Type.Title)
                Txt(if (hour == first) "Adesso" else "Tra ${hour - first} h", style = Type.Small, color = Ink.Muted)
            }
            val value = world.user?.let { if (field == MeteoField.CAPE) meteo.cape(it.point, meteo.times[hour]) else meteo.shear(it.point, meteo.times[hour]) }
            if (value != null) Stat("da te", value.roundToInt().toString(), field.unit)
            else Stat("massimo", meteo.peak(field, hour).roundToInt().toString(), field.unit)
        }
        Slider(hour.toFloat(), "Ora della previsione", Modifier.padding(top = 6.dp), first.toFloat()..meteo.times.lastIndex.toFloat(), ticks = 7) {
            state.hour = it.roundToInt()
        }
        Spacer(
            Modifier.padding(top = 10.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                .background(Brush.horizontalGradient(MeteoScale.bar.map { Color(it) })),
        )
        Row(Modifier.fillMaxWidth().padding(top = 5.dp)) {
            Txt("debole", Modifier.weight(1f), style = Type.Tiny, color = Ink.Faint)
            Txt("${field.top.roundToInt()} ${field.unit} e oltre", style = Type.Tiny, color = Ink.Faint)
        }
    }
    Txt("Modello ICON-2I di ItaliaMeteo, griglia di circa 100 km.", Modifier.padding(top = 10.dp), style = Type.Tiny, color = Ink.Faint)
}

@Composable
private fun Alerts(bulletin: Bulletin?) {
    if (bulletin == null) {
        Txt("Il bollettino non è ancora arrivato.", color = Ink.Muted)
        return
    }
    val groups = bulletin.alerted.groupBy { it.shown }.toSortedMap(compareByDescending { it.ordinal })
    if (groups.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(Ink.Good)
            Txt("Nessuna zona in allerta oggi.", Modifier.padding(start = 10.dp), color = Ink.Muted)
        }
        return
    }
    for ((level, zones) in groups) Row(Modifier.padding(vertical = 5.dp)) {
        Dot(Ink.hydro(level), Modifier.padding(top = 6.dp))
        Column(Modifier.padding(start = 10.dp)) {
            val name = when (level) {
                HydroLevel.RED -> "rossa"
                HydroLevel.ORANGE -> "arancione"
                else -> "gialla"
            }
            Txt("${Format.count(zones.size, "zona", "zone")} in allerta $name", style = Type.Label)
            Txt(zones.joinToString { it.name }, style = Type.Small, color = Ink.Muted, lines = 3)
        }
    }
}

@Composable
private fun Outlook(outlook: OutlookMap?) {
    val links = LocalUriHandler.current
    if (outlook == null) {
        Txt("La mappa di oggi non è ancora arrivata.", color = Ink.Muted)
    } else {
        val image by produceState<ImageBitmap?>(null, outlook.url) {
            value = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(outlook.image, 0, outlook.image.size)?.asImageBitmap() }
        }
        Txt(outlook.day.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ITALY)).replaceFirstChar { it.uppercase() }, style = Type.Small, color = Ink.Muted)
        outlook.reading?.let { reading ->
            Txt("Livello ${reading.level} su 3", Modifier.padding(top = 6.dp), style = Type.Label)
            if (reading.summary.isNotBlank()) Txt(reading.summary, Modifier.padding(top = 2.dp), style = Type.Small, color = Ink.Muted)
        }
        image?.let {
            Image(
                it, "Mappa PRETEMP",
                Modifier.padding(top = 12.dp).fillMaxWidth().aspectRatio(it.width / it.height.toFloat()).clip(RoundedCornerShape(20.dp))
                    .tap("Apri PRETEMP", shrink = 0.98f) { runCatching { links.openUri(OutlookSource.HOME) } },
                contentScale = ContentScale.Fit,
            )
        }
    }
    Action("Apri ESTOFEX", Modifier.fillMaxWidth().padding(top = 14.dp), R.drawable.ic_open, Tone.QUIET) {
        runCatching { links.openUri(OutlookSource.ESTOFEX) }
    }
}
