package com.rfwatch.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.WarnAmber

/** A titled panel shared by the camera finder and the room sweep. */
@Composable
internal fun PlacePanel(title: String, accent: Color = ConsoleOutline, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = ConsolePanel), border = BorderStroke(1.dp, accent),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, Modifier.semantics { heading() }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

/** What to do when a camera is found or suspected. Order follows techsafety.org's guide to cameras: safety, then proof, then removal. */
@Composable
internal fun FoundCameraAdvice() {
    PlacePanel("If you find a camera", WarnAmber.copy(alpha = 0.6f)) {
        listOf(
            "Your safety first. Whoever put it there may be watching, and may see you find it. If you feel unsafe, leave.",
            "If it's safe, photograph it where it is before touching it. Note the date, time and place.",
            "Covering or unplugging it can warn that person, and moving it can spoil evidence. Ask the police first if you can.",
            "Tell the police. In a hotel or rental, tell the booking company too, and don't face the owner alone.",
            "If a partner or ex may be behind it, a domestic abuse service can help you plan. Contact them out of the camera's view, on a phone that person can't get into.",
        ).forEachIndexed { i, line -> Text("${i + 1}. $line", fontSize = 12.sp, color = ConsoleMuted) }
    }
}

/** A dark or locked screen would stop the camera and slow the scans half-way. */
@Composable
internal fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}
