package com.navier.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.glass

@Composable
fun Welcome(onStart: () -> Unit) = Box(
    Modifier.fillMaxSize().background(Color(0x99070B16)).clickable(remember { MutableInteractionSource() }, null) {},
    contentAlignment = Alignment.BottomCenter,
) {
    Column(
        Modifier.systemBarsPadding().padding(12.dp).widthIn(max = 480.dp).fillMaxWidth().glass(Glass.FROSTED, corner = 38.dp)
            .verticalScroll(rememberScrollState()).padding(26.dp),
    ) {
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
private fun Point(icon: Int, text: String) = Row(Modifier.padding(top = 20.dp)) {
    Icon(icon, Modifier.padding(top = 1.dp), size = 20.dp, color = Ink.AccentSoft)
    Txt(text, Modifier.padding(start = 14.dp), style = Type.Small, color = Ink.Text)
}
