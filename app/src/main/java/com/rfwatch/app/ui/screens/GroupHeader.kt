package com.rfwatch.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.ui.DeviceTier
import com.rfwatch.app.ui.categoryTier
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.detect.Category

/** Which groups were opened or closed by hand; kept across rotation. */
internal val OpenGroupsSaver = listSaver<SnapshotStateMap<String, Boolean>, String>(
    save = { m -> m.map { "${it.key}=${it.value}" } },
    restore = { l -> mutableStateMapOf<String, Boolean>().apply { l.forEach { put(it.substringBefore('='), it.endsWith("=true")) } } },
)

/**
 * Heading of one group, on Find and Devices; it stays at the top while its devices scroll. [onToggle] is null while the
 * group can't be closed. [flaggedCount] is said only while the group is closed. A null [category] is "Yours & trusted",
 * unless this is the [flaggedGroup].
 */
@Composable
internal fun GroupHeader(
    category: Category?, count: Int, flaggedCount: Int, open: Boolean, onToggle: (() -> Unit)?, flaggedGroup: Boolean = false,
) {
    val color = if (flaggedGroup) WarnAmber else category?.let { categoryColor(it) } ?: OkGreen
    val alert = flaggedGroup || category?.let { categoryTier(it) } == DeviceTier.ALERT
    // With very large text the title wraps and the flagged count goes under it, so neither is cut off.
    val large = LocalDensity.current.fontScale > 1.3f
    val flaggedText: @Composable () -> Unit = {
        if (!open && flaggedCount > 0) Text("· $flaggedCount flagged", color = WarnAmber, fontSize = 12.sp, maxLines = 1)
    }
    Row(
        Modifier.fillMaxWidth().background(ConsoleBackground)
            .background(if (alert) color.copy(alpha = 0.08f) else Color.Transparent)
            .let { if (onToggle != null) it.clickable(onClickLabel = if (open) "Close" else "Open", role = Role.Button, onClick = onToggle) else it }
            .semantics(mergeDescendants = true) { heading(); stateDescription = if (open) "Open" else "Closed" }
            .heightIn(min = 40.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(if (open) "▾" else "▸", color = ConsoleMuted, fontSize = 13.sp, modifier = Modifier.clearAndSetSemantics {})
        Icon(if (flaggedGroup) Icons.Filled.Warning else category?.let { categoryIcon(it) } ?: Icons.Filled.Star, null, tint = color, modifier = Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                (if (flaggedGroup) "Flagged" else category?.title ?: "Yours & trusted").uppercase(), fontSize = 11.5.sp, letterSpacing = 1.sp,
                color = if (alert) color else Color.Unspecified, fontWeight = FontWeight.SemiBold,
                maxLines = if (large) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
            )
            if (large) flaggedText()
        }
        Text("$count", color = color, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        if (!large) flaggedText()
    }
}
