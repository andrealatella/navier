package com.navier.app.ui

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.navier.app.R
import com.navier.app.ui.kit.Action
import com.navier.app.ui.kit.Glass
import com.navier.app.ui.kit.Icon
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Tone
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.glass
import com.navier.app.ui.kit.tap

@Composable
fun Welcome(state: HomeState, ask: Requests) = Box(
    Modifier.fillMaxSize().background(Color(0x99070B16)).clickable(remember { MutableInteractionSource() }, null) {},
    contentAlignment = Alignment.BottomCenter,
) {
    AnimatedContent(
        state.introducing, label = "welcome", contentAlignment = Alignment.BottomCenter,
        transitionSpec = { fadeIn(tween(260, 120)) togetherWith fadeOut(tween(120)) },
    ) { second -> if (second) Foreground(state.blocked, ask) else Start(ask.start) }
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.systemBarsPadding().padding(12.dp).widthIn(max = 480.dp).fillMaxWidth().glass(Glass.FROSTED, corner = 38.dp)
        .verticalScroll(rememberScrollState()).padding(26.dp),
    content = content,
)

@Composable
private fun Start(onStart: () -> Unit) {
    Page {
        Image(painterResource(R.drawable.logo_mark), null, Modifier.size(72.dp))
        Txt("Navier", Modifier.padding(top = 16.dp), style = Type.Figure)
        Txt("Segue i temporali in Italia dal vivo e ti dice dove stanno andando.", Modifier.padding(top = 4.dp), color = Ink.Muted)
        Point(R.drawable.ic_locate, "Usa la posizione per calcolare distanze, arrivi e allarmi. Resta sul dispositivo, salvo la partenza inviata al servizio di percorsi e al co-pilota.")
        Point(R.drawable.ic_shield, "È uno strumento amatoriale. Segui sempre i bollettini ufficiali e le indicazioni delle autorità.")
        Point(R.drawable.ic_speed, "Chi guida non usa lo schermo: lascia l'app a chi ti accompagna o ascolta la voce.")
        Action("Inizia", Modifier.fillMaxWidth().padding(top = 26.dp), onClick = onStart)
    }
}

@Composable
private fun Foreground(blocked: Boolean, ask: Requests) {
    Page {
        Txt("Navier in primo piano", style = Type.Display)
        Txt("Serve per la navigazione con Google Maps.", Modifier.padding(top = 4.dp), color = Ink.Muted)
        Point(R.drawable.ic_layers, "Mentre Maps ti guida, un piccolo riquadro mostra cella, fulmini e microfono.")
        Point(R.drawable.ic_route, "Se la cella si sposta, Navier ti avvisa a voce e aggiorna la meta in Maps senza farti toccare lo schermo.")
        Point(R.drawable.ic_shield, "Compare solo durante una caccia avviata con Parti.")
        if (blocked) Restricted(ask.appInfo, Modifier.padding(top = 20.dp))
        else Txt("Nella schermata che si apre, scegli Navier e attivalo.", Modifier.padding(top = 22.dp), style = Type.Small, color = Ink.Muted)
        Action("Consenti", Modifier.fillMaxWidth().padding(top = 18.dp), onClick = ask.allowOverlay)
        Action("Non ora", Modifier.fillMaxWidth().padding(top = 8.dp), tone = Tone.QUIET, onClick = ask.finish)
        Txt("Senza, confermi ogni cambio di meta dalla notifica. Puoi attivarlo dopo, dalle impostazioni.", Modifier.padding(top = 12.dp), style = Type.Small, color = Ink.Faint)
    }
}

@Composable
fun Restricted(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
    Column(modifier.fillMaxWidth().tap("Apri le informazioni dell'app", shrink = 0.98f, onClick = onOpen).background(Ink.Fill, RoundedCornerShape(18.dp)).padding(14.dp)) {
        Txt("La voce è bloccata?", style = Type.Label)
        Txt("Tocca qui, poi nel menu in alto a destra scegli Consenti impostazioni con limitazioni.", Modifier.padding(top = 2.dp), style = Type.Small, color = Ink.Muted)
    }
}

@Composable
private fun Point(icon: Int, text: String) = Row(Modifier.padding(top = 20.dp)) {
    Icon(icon, Modifier.padding(top = 1.dp), size = 20.dp, color = Ink.AccentSoft)
    Txt(text, Modifier.padding(start = 14.dp), style = Type.Small, color = Ink.Text)
}
