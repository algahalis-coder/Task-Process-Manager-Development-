package com.example.taskprocessmanager

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Satu kolom di sebelah kanan kolom Nama. */
data class TableColumn(
    val title: String,
    val width: Dp,
    val alignEnd: Boolean = false,
    val text: (ProcessInfo) -> String,
)

data class TableRow(
    val p: ProcessInfo,
    val depth: Int = 0,
    val hasChildren: Boolean = false,
    val expanded: Boolean = false,
)

private val NAME_WIDTH = 220.dp
private val ROW_HEIGHT = 56.dp
private val INDENT = 14.dp
private const val MAX_INDENT_LEVELS = 6

private val RED_KILLING = Color(0xFFFFCDD2)
private val RED_DONE = Color(0xFFEF5350)
private val RED_TEXT = Color(0xFF3B0000)

/**
 * Tabel proses yang bisa digeser ke kiri dan kanan. Kolom Nama tetap diam di kiri,
 * judul kolom ikut bergeser, dan bilah geser terlihat di bagian bawah.
 *
 * [sortIndex]: -1 = kolom Nama, 0.. = indeks kolom, null = tanpa urutan.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ProcessTable(
    rows: List<TableRow>,
    columns: List<TableColumn>,
    tree: Boolean,
    kills: Map<Int, KillMark>,
    resolver: AppResolver,
    sortIndex: Int?,
    sortDesc: Boolean,
    onSort: ((Int) -> Unit)?,
    onToggle: (Int) -> Unit,
    onOpenMenu: (ProcessInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hScroll = rememberScrollState()

    Column(modifier.fillMaxSize()) {
        // ----- judul
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            HeaderCell(
                title = stringResource(R.string.col_name),
                width = NAME_WIDTH,
                alignEnd = false,
                sortMark = sortMark(sortIndex, -1, sortDesc),
                onClick = onSort?.let { f -> { f(-1) } },
            )
            Row(Modifier.weight(1f).horizontalScroll(hScroll)) {
                columns.forEachIndexed { i, c ->
                    HeaderCell(
                        title = c.title,
                        width = c.width,
                        alignEnd = c.alignEnd,
                        sortMark = sortMark(sortIndex, i, sortDesc),
                        onClick = onSort?.let { f -> { f(i) } },
                    )
                }
            }
        }
        HorizontalDivider()

        // ----- isi
        LazyColumn(Modifier.weight(1f)) {
            items(rows, key = { it.p.pid }) { r ->
                val mark = kills[r.p.pid]
                val bg = when (mark?.status) {
                    KillStatus.KILLING -> RED_KILLING
                    KillStatus.DONE, KillStatus.FAILED -> RED_DONE
                    null -> Color.Transparent
                }
                val onRed = mark != null
                val strike = mark?.status == KillStatus.KILLING || mark?.status == KillStatus.DONE
                val textColor = if (onRed) RED_TEXT else MaterialTheme.colorScheme.onSurface
                val subColor = if (onRed) RED_TEXT else MaterialTheme.colorScheme.onSurfaceVariant

                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(ROW_HEIGHT)
                            .background(bg),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // kolom Nama (tetap)
                        Row(
                            Modifier
                                .width(NAME_WIDTH)
                                .fillMaxSize()
                                .combinedClickable(
                                    onClick = { if (tree && r.hasChildren) onToggle(r.p.pid) },
                                    onDoubleClick = { onOpenMenu(r.p) },
                                    onLongClick = { onOpenMenu(r.p) },
                                )
                                .padding(start = 4.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (tree) {
                                Spacer(Modifier.width(INDENT * r.depth.coerceAtMost(MAX_INDENT_LEVELS)))
                                Box(
                                    Modifier
                                        .width(24.dp)
                                        .fillMaxSize()
                                        .clickable(enabled = r.hasChildren) { onToggle(r.p.pid) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (r.hasChildren) {
                                        Text(if (r.expanded) "▾" else "▸", color = textColor)
                                    }
                                }
                            } else {
                                Spacer(Modifier.width(4.dp))
                            }
                            AppIcon(r.p.pkg, resolver, 28.dp)
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    r.p.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = textColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textDecoration = if (strike) TextDecoration.LineThrough else null,
                                )
                                val sub = when (mark?.status) {
                                    KillStatus.KILLING -> stringResource(R.string.kill_killing)
                                    KillStatus.DONE -> stringResource(R.string.kill_done)
                                    KillStatus.FAILED -> stringResource(R.string.kill_failed)
                                    null -> r.p.subText
                                }
                                if (sub != null) {
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = subColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        // kolom lain (bergeser)
                        Row(
                            Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .horizontalScroll(hScroll),
                        ) {
                            columns.forEach { c ->
                                Box(
                                    Modifier
                                        .width(c.width)
                                        .fillMaxSize()
                                        .padding(horizontal = 8.dp),
                                    contentAlignment = if (c.alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
                                ) {
                                    Text(
                                        c.text(r.p),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = textColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }

        // ----- bilah geser di bawah
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(NAME_WIDTH))
            HScrollbar(hScroll, Modifier.weight(1f))
        }
    }
}

private fun sortMark(sortIndex: Int?, index: Int, desc: Boolean): String =
    if (sortIndex == index) (if (desc) " ▼" else " ▲") else ""

@Composable
private fun HeaderCell(
    title: String,
    width: Dp,
    alignEnd: Boolean,
    sortMark: String,
    onClick: (() -> Unit)?,
) {
    Box(
        Modifier
            .width(width)
            .height(40.dp)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 8.dp),
        contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Text(
            title + sortMark,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Bilah geser horizontal yang terlihat dan bisa ditarik dengan jari. */
@Composable
fun HScrollbar(state: androidx.compose.foundation.ScrollState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var trackPx by remember { mutableIntStateOf(0) }
    val max = state.maxValue
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val thumbColor = MaterialTheme.colorScheme.primary

    Box(
        modifier
            .height(20.dp)
            .onSizeChanged { trackPx = it.width }
            .pointerInput(max, trackPx) {
                detectHorizontalDragGestures { change, dx ->
                    change.consume()
                    if (trackPx > 0 && max > 0) {
                        val minThumb = 24.dp.toPx()
                        val thumb = (trackPx.toFloat() * trackPx / (trackPx + max)).coerceAtLeast(minThumb)
                        val room = (trackPx - thumb).coerceAtLeast(1f)
                        scope.launch { state.scrollBy(dx * max / room) }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val barH = 6.dp.toPx()
            val y = (size.height - barH) / 2f
            val radius = CornerRadius(barH / 2f, barH / 2f)
            drawRoundRect(trackColor, Offset(0f, y), Size(size.width, barH), radius)
            if (state.maxValue > 0) {
                val content = size.width + state.maxValue
                val thumb = (size.width * size.width / content).coerceAtLeast(24.dp.toPx())
                val x = (size.width - thumb) * state.value / state.maxValue
                drawRoundRect(thumbColor, Offset(x, y), Size(thumb, barH), radius)
            }
        }
    }
}
