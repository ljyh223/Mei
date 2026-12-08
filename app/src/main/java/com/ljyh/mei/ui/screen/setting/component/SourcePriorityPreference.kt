package com.ljyh.mei.ui.screen.setting.component

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ljyh.mei.playback.source.SourceEntry
import com.ljyh.mei.playback.source.SourcePriority

/**
 * Source chain as an ordered list: rows move up and down, removable nodes switch on and off.
 * The official source is always on and only changes position.
 */
@Composable
fun SourcePriorityPreference(
    priority: SourcePriority,
    onPriorityChange: (SourcePriority) -> Unit,
) {
    priority.order.forEachIndexed { index, entry ->
        val enabled = entry in priority.enabled
        PreferenceEntry(
            title = { Text(entry.label) },
            description = entry.description(enabled),
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onPriorityChange(priority.withMove(index, -1)) },
                        enabled = index > 0,
                    ) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = "提高${entry.label}的优先级")
                    }
                    IconButton(
                        onClick = { onPriorityChange(priority.withMove(index, 1)) },
                        enabled = index < priority.order.lastIndex,
                    ) {
                        Icon(Icons.Rounded.ArrowDownward, contentDescription = "降低${entry.label}的优先级")
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { onPriorityChange(priority.withEnabled(entry, it)) },
                        enabled = entry.isRemovable,
                        modifier = Modifier.semantics {
                            contentDescription = if (enabled) "停用${entry.label}" else "启用${entry.label}"
                        },
                    )
                }
            },
        )
    }
}

private fun SourceEntry.description(enabled: Boolean): String = when (this) {
    SourceEntry.NetEase -> "官方音源，始终在链上"
    SourceEntry.LxGroup ->
        if (enabled) "按脚本顺序并发择优，最长等待 18 秒" else "未启用，不参与解析"
    SourceEntry.Unblock ->
        if (enabled) "QQ / 酷我 / 咪咕解析，最长等待 15 秒" else "未启用，不参与解析"
}
