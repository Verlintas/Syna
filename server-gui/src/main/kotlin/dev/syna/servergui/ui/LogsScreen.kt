package dev.syna.servergui.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.syna.servergui.core.LogEntry
import dev.syna.servergui.core.LogLevel
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val logTimeFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

@Composable
fun LogsScreen(
    logs: List<LogEntry>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    val listState = rememberLazyListState()
    var autoScroll by remember { mutableStateOf(true) }

    LaunchedEffect(logs.size, autoScroll) {
        if (autoScroll && logs.isNotEmpty()) {
            listState.scrollToItem(logs.lastIndex)
        }
    }

    val plainText = remember(logs) {
        logs.joinToString("\n") { "${logTimeFormat.format(it.timestamp)} ${it.message}" }
    }

    Column(modifier.fillMaxSize()) {
        Notice(
            message = strings[StringKey.LOGS_BANNER_MESSAGE],
            color = SynaColors.Blue,
            title = strings[StringKey.LOGS_BANNER_TITLE],
        )
        Spacer(Modifier.height(14.dp))

        val shape = RoundedCornerShape(18.dp)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(SynaColors.Surface)
                .border(1.dp, SynaColors.Border, shape),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    SectionLabel(strings[StringKey.SECTION_LIVE_OUTPUT], heading = true)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (logs.isEmpty()) {
                            strings[StringKey.LOGS_EMPTY_COUNT]
                        } else {
                            strings.format(StringKey.LOGS_LINE_COUNT, logs.size)
                        },
                        color = SynaColors.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        strings[StringKey.LOGS_AUTO_SCROLL],
                        color = SynaColors.Muted,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Spacer(Modifier.width(7.dp))
                    Switch(
                        checked = autoScroll,
                        onCheckedChange = { autoScroll = it },
                        modifier = Modifier.semantics {
                            contentDescription = strings[StringKey.LOGS_AUTO_SCROLL_DESC]
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = SynaColors.OnCoral,
                            checkedTrackColor = SynaColors.Coral,
                            uncheckedThumbColor = SynaColors.Muted,
                            uncheckedTrackColor = SynaColors.SurfaceRaised,
                            uncheckedBorderColor = SynaColors.BorderStrong,
                        ),
                    )
                    Spacer(Modifier.width(8.dp))
                    CopyButton(
                        plainText,
                        label = strings[StringKey.LOGS_COPY],
                        enabled = logs.isNotEmpty(),
                    )
                    GhostButton(
                        strings[StringKey.BUTTON_CLEAR],
                        onClick = onClear,
                        enabled = logs.isNotEmpty(),
                    )
                }
            }

            HorizontalDivider(color = SynaColors.Border)

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (logs.isEmpty()) {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(SynaColors.BorderStrong),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            strings[StringKey.LOGS_EMPTY_TITLE],
                            color = SynaColors.Text,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            strings[StringKey.LOGS_EMPTY_DESC],
                            color = SynaColors.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 14.dp),
                    ) {
                        items(logs, key = { it.sequence }) { entry ->
                            LogRow(entry)
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(listState),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .padding(vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    val color = when (entry.level) {
        LogLevel.INFO -> SynaColors.Text.copy(alpha = 0.82f)
        LogLevel.WARN -> SynaColors.Gold
        LogLevel.ERROR -> SynaColors.CoralBright
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = logTimeFormat.format(entry.timestamp),
            modifier = Modifier.width(88.dp),
            color = SynaColors.Faint,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 17.sp,
        )
        Text(
            text = entry.message,
            modifier = Modifier.weight(1f),
            color = color,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
            fontWeight = if (entry.level == LogLevel.ERROR) FontWeight.Medium else FontWeight.Normal,
        )
    }
}
