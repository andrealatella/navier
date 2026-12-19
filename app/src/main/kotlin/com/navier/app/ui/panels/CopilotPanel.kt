package com.navier.app.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.navier.app.R
import com.navier.app.copilot.CopilotStatus
import com.navier.app.core.ChatKind
import com.navier.app.core.ChatMessage
import com.navier.app.core.ChatRole
import com.navier.app.core.Config
import com.navier.app.core.Prefs
import com.navier.app.core.Urgency
import com.navier.app.ui.Format
import com.navier.app.ui.HomeState
import com.navier.app.ui.Mic
import com.navier.app.ui.Panel
import com.navier.app.ui.kit.Action
import com.navier.app.ui.kit.Dot
import com.navier.app.ui.kit.Field
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.SmallIcon
import com.navier.app.ui.kit.ToggleRow
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.tap
import com.navier.app.voice.Hearing

private val SUGGESTIONS = listOf("Com'è la situazione?", "Qual è la cella più pericolosa?", "Da che lato mi conviene stare?")

@Composable
fun CopilotPanel(
    state: HomeState,
    prefs: Prefs,
    status: CopilotStatus,
    messages: List<ChatMessage>,
    hearing: Hearing,
    onMic: () -> Unit,
) {
    val copilot = state.graph.copilot
    var draft by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(messages.size, status.busy) { if (messages.isNotEmpty()) list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }

    if (!status.ready) {
        Column(Modifier.fillMaxSize().padding(PanelPadding)) {
            Txt("Co-pilota", style = Type.Display)
            Txt(
                "Risponde a voce su celle, rischi e posizionamento, usando solo i dati che vedi sulla mappa. " +
                    "Funziona con la tua chiave Gemini, che resta cifrata su questo dispositivo.",
                Modifier.padding(top = 8.dp, bottom = 22.dp), color = Ink.Muted,
            )
            Action("Aggiungi la chiave", Modifier.fillMaxWidth()) { state.open(Panel.SETTINGS) }
            Txt("Gli allarmi di sicurezza funzionano anche senza.", Modifier.padding(top = 14.dp), style = Type.Small, color = Ink.Faint)
        }
        return
    }

    fun send() {
        copilot.ask(draft)
        draft = ""
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.weight(1f), list, PanelPadding, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Txt("Co-pilota", style = Type.Display)
                Txt("${status.callsToday} richieste su ${Config.COPILOT_DAILY_LIMIT} oggi", Modifier.padding(top = 2.dp), style = Type.Small, color = Ink.Faint)
                ToggleRow("Commenti spontanei", prefs.proactive, detail = "Interviene quando la situazione cambia") { on ->
                    state.graph.prefs.update { it.copy(proactive = on) }
                }
            }
            if (messages.isEmpty()) items(SUGGESTIONS) { text ->
                Txt(
                    text,
                    Modifier.tap(text) { copilot.ask(text) }.background(Ink.Fill, RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 13.dp),
                    color = Ink.AccentSoft,
                )
            }
            items(messages, key = { it.id }) { Bubble(it) }
            if (status.busy) item { Txt("Sto guardando i dati", style = Type.Small, color = Ink.Muted) }
        }
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(
                value = if (hearing.active) hearing.partial else draft,
                hint = if (hearing.active) "Ti ascolto" else "Chiedi al co-pilota",
                modifier = Modifier.weight(1f),
                options = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                actions = KeyboardActions(onSend = { send() }),
                trailing = { if (draft.isNotBlank()) SmallIcon(R.drawable.ic_send, "Invia") { send() } },
            ) { draft = it }
            Spacer(Modifier.padding(start = 10.dp))
            Mic(hearing, 52.dp, onMic)
        }
    }
}

@Composable
private fun Bubble(message: ChatMessage) {
    val mine = message.role == ChatRole.USER
    val system = message.role == ChatRole.SYSTEM
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        if (!mine && !system && (message.kind == ChatKind.ALERT || message.urgency != Urgency.INFO)) {
            val color = when (message.urgency) {
                Urgency.WARNING -> Ink.Severe
                Urgency.CAUTION -> Ink.Watch
                Urgency.INFO -> Ink.Calm
            }
            Row(Modifier.padding(start = 2.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Dot(color, size = 7.dp)
                Txt(if (message.kind == ChatKind.ALERT) "Sull'allarme" else "Attenzione", Modifier.padding(start = 7.dp), style = Type.Tiny, color = color)
            }
        }
        Box(
            Modifier.widthIn(max = 310.dp).background(
                when {
                    mine -> Ink.Accent
                    system -> Ink.Fill.copy(alpha = 0.04f)
                    else -> Ink.Fill
                },
                RoundedCornerShape(20.dp, 20.dp, if (mine) 6.dp else 20.dp, if (mine) 20.dp else 6.dp),
            ).padding(horizontal = 15.dp, vertical = 11.dp),
        ) { Txt(message.text, color = if (system) Ink.Muted else Ink.Text) }
        Txt(Format.clock(message.t), Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp), style = Type.Tiny, color = Ink.Faint)
        Spacer(Modifier.height(2.dp))
    }
}
