package com.rfwatch.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.alerts.AlertManager
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsolePanelRaised
import com.rfwatch.app.ui.theme.ConsoleText
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/**
 * Calm dismissible alert banner shown at the top edge over every tab when an alert fires,
 * paired with a subtle pulsing border glow. The rest of the screen stays readable and interactive.
 */
@Composable
fun AlertFlashOverlay(flashes: SharedFlow<AlertManager.FlashRequest>) {
    var current by remember { mutableStateOf<AlertManager.FlashRequest?>(null) }
    val glowAlpha = remember { Animatable(0f) }

    LaunchedEffect(flashes) {
        flashes.collect { req ->
            current = req
        }
    }

    LaunchedEffect(current) {
        if (current == null) {
            glowAlpha.snapTo(0f)
            return@LaunchedEffect
        }
        coroutineScope {
            val glow = launch {
                repeat(GLOW_PULSES) {
                    glowAlpha.animateTo(0.42f, tween(550))
                    glowAlpha.animateTo(0.14f, tween(650))
                }
            }
            // Timed on its own: with animations turned off in Android, the pulses finish at once.
            delay(GLOW_PULSES * 1_200L + 1_200L)
            glow.cancel()
        }
        glowAlpha.animateTo(0f, tween(400))
        current = null
    }

    val req = current ?: return
    val accent = Color(req.colorArgb)

    Box(Modifier.fillMaxSize()) {
        // Subtle perimeter glow (does not obscure content or intercept touches).
        Box(
            Modifier
                .fillMaxSize()
                .border(BorderStroke(3.dp, accent.copy(alpha = glowAlpha.value))),
        )

        AnimatedVisibility(
            visible = true,
            enter = fadeIn(tween(220)) + slideInVertically { -it },
            exit = fadeOut(tween(220)) + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { current = null },
                shape = RoundedCornerShape(14.dp),
                color = ConsolePanelRaised.copy(alpha = 0.96f),
                border = BorderStroke(1.5.dp, accent.copy(alpha = 0.72f)),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .background(accent.copy(alpha = 0.16f + glowAlpha.value * 0.2f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.NotificationsActive,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            req.title.ifBlank { "Alert" },
                            color = ConsoleText,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Tap to dismiss",
                            color = ConsoleMuted,
                            fontSize = 11.sp,
                        )
                    }
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Dismiss alert",
                        tint = ConsoleMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private const val GLOW_PULSES = 3
