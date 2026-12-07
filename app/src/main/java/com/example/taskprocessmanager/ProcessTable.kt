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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Satu kolom di sebelah kanan kolom Nama. [pill] memberi warna latar pada angkanya (opsional). */
data class TableColumn(
    val title: String,
    val width: Dp,
    val alignEnd: Boolean = false,
    val pill: ((ProcessInfo) -> Pill?)? = null,
    val text: (ProcessInfo) -> String,
)

data class TableRow(
    val p: ProcessInfo,
    val depth: Int = 0,
    val hasChildren: Boolean = false,
    val expanded: Boolean = false,
    /** Jumlah semua keturunan; ditulis "Nama (n)" bila lebih dari nol. */
    val descendants: Int = 0,
)

private val MIN_NAME_WIDTH = 220.dp
private val ROW_HEIGHT = 56.dp
private val INDENT = 14.dp
private const val MAX_INDENT_LEVELS = 6
private val CHAR_WIDTH = 8.5.dp

private val RED_KILLING = Color(0xFFFFCDD2)
private val RED_DONE = Color(0xFFEF5350)
private val RED_TEXT = Color(0xFF3B0000)

/**
 * Tabel proses. Seluruh tabel (judul, Nama, dan semua kolom) bergeser ke kiri dan kanan bersama
 * lewat satu bilah geser di bawah; gulir atas-bawah bebas. Kolom Nama selebar nama terpanjang,
 * jadi nama tidak dipotong.
 *
 * [sortIndex]: -1 = kolom Nama, 0.. = indeks kolom, null = tanpa urutan.
 * [modes]: mode per paket, untuk lencana kecil di bawah nama.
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
    modes: Map<String, Int> = emptyMap(),
) {
    val hScroll = rememberScrollState()
    val ctx = LocalContext.current

    // Lebar kolom Nama dari teks terpanjang (perkiraan per huruf) ditambah lekukan dan ikon.
    val nameWidth = remember(rows, modes) {
        var longest = 0f
        var maxDepth = 0
        for (r in rows) {
            val sub = r.p.subText?.length ?: 0
            val mode = r.p.pkg?.let { modes[it] }?.takeIf { it != Modes.NORMAL }?.let { 12 } ?: 0
            val shown = r.p.displayName.length + (if (r.descendants > 0) r.descendants.toString().length + 3 else 0)
            val chars = maxOf(shown.toFloat(), (sub + mode) * 0.85f)
            if (chars > longest) longest = chars
            if (r.depth > maxDepth) maxDepth = r.depth
        }
        val indent = INDENT * maxDepth.coerceAtMost(MAX_INDENT_LEVELS)
        (CHAR_WIDTH * longest + 80.dp + indent).coerceIn(MIN_NAME_WIDTH, 900.dp)
    }
    val contentWidth = nameWidth + columns.fold(0.dp) { acc, c -> acc + c.width }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val tableWidth = if (contentWidth > maxWidth) contentWidth else maxWidth

        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .horizontalScroll(hScroll),
            ) {
                Column(Modifier.width(tableWidth).fillMaxHeight()) {
                    // ----- judul
                    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)) {
                        HeaderCell(
                            title = stringResource(R.string.col_name),
                            width = nameWidth,
                            alignEnd = false,
                            sortMark = sortMark(sortIndex, -1, sortDesc),
                            onClick = onSort?.let { f -> { f(-1) } },
                        )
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
                    HorizontalDivider()

                    // ----- isi
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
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
                            val group = r.p.isGroup

                            Column {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(ROW_HEIGHT)
                                        .background(bg),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    // kolom Nama
                                    Row(
                                        Modifier
                                            .width(nameWidth)
                                            .fillMaxHeight()
                                            .combinedClickable(
                                                onClick = { if (tree && r.hasChildren) onToggle(r.p.pid) },
                                                onDoubleClick = { if (!group) onOpenMenu(r.p) },
                                                onLongClick = { if (!group) onOpenMenu(r.p) },
                                            )
                                            .padding(start = 4.dp, end = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (tree) {
                                            Spacer(Modifier.width(INDENT * r.depth.coerceAtMost(MAX_INDENT_LEVELS)))
                                            Box(
                                                Modifier
                                                    .width(24.dp)
                                                    .fillMaxHeight()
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
                                        if (r.p.isService && r.p.pkg != null) {
                                            ServiceAppIcon(r.p.pkg!!, resolver, 28.dp)
                                        } else {
                                            AppIcon(r.p.pkg, resolver, 28.dp)
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Column {
                                            Text(
                                                r.p.displayName +
                                                    (if (r.descendants > 0) " (${r.descendants})" else ""),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = textColor,
                                                maxLines = 1,
                                                softWrap = false,
                                                textDecoration = if (strike) TextDecoration.LineThrough else null,
                                            )
                                            val modeText = r.p.pkg
                                                ?.takeIf { !r.p.isService }
                                                ?.let { modes[it] }
                                                ?.takeIf { it != Modes.NORMAL }
                                                ?.let { "[" + ctx.getString(Modes.shortRes(it)) + "]" }
                                            val base = when (mark?.status) {
                                                KillStatus.KILLING -> stringResource(R.string.kill_killing)
                                                KillStatus.DONE -> stringResource(R.string.kill_done)
                                                KillStatus.FAILED -> stringResource(R.string.kill_failed)
                                                null -> if (r.p.isService) {
                                                    stringResource(if (r.p.state == 'F') R.string.svc_foreground else R.string.svc_background)
                                                } else {
                                                    r.p.subText
                                                }
                                            }
                                            val sub = listOfNotNull(base, modeText).joinToString(" · ")
                                            if (sub.isNotEmpty()) {
                                                Text(
                                                    sub,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = subColor,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                    }

                                    // kolom lain
                                    columns.forEach { c ->
                                        Box(
                                            Modifier
                                                .width(c.width)
                                                .fillMaxHeight()
                                                .padding(horizontal = 8.dp),
                                            contentAlignment = if (c.alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
                                        ) {
                                            val isSvc = r.p.isService
                                            val pill = if (onRed || isSvc) null else c.pill?.invoke(r.p)
                                            Text(
                                                if (isSvc) "" else c.text(r.p),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = pill?.fg ?: textColor,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = if (pill != null) {
                                                    Modifier
                                                        .background(pill.bg, RoundedCornerShape(6.dp))
                                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                        }
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }

            // ----- bilah geser di bawah, selebar seluruh tabel
            HScrollbar(hScroll, Modifier.fillMaxWidth())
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

/** Kolom Baca/Tulis disk dan Unduh/Unggah jaringan; [with] menerima (id, kolom). */
fun extraColumns(
    ctx: android.content.Context,
    disk: Boolean,
    net: Boolean,
    pss: Boolean = false,
): List<Pair<String, TableColumn>> {
    val out = ArrayList<Pair<String, TableColumn>>()
    if (pss) {
        out.add("pss" to TableColumn(ctx.getString(R.string.col_pss), 90.dp, alignEnd = true, pill = { if (it.pssKb >= 0) ramPill(it.pssKb) else null }) { if (it.pssKb >= 0) formatBytes(it.pssKb * 1024) else "–" })
    }
    if (disk) {
        out.add("read" to TableColumn(ctx.getString(R.string.col_read), 90.dp, alignEnd = true, pill = { ioPill(it.readBps) }) { ioText(it.readBps) })
        out.add("write" to TableColumn(ctx.getString(R.string.col_write), 90.dp, alignEnd = true, pill = { ioPill(it.writeBps) }) { ioText(it.writeBps) })
    }
    if (net) {
        out.add("down" to TableColumn(ctx.getString(R.string.col_net_down), 90.dp, alignEnd = true, pill = { ioPill(it.netDownBps) }) { ioText(it.netDownBps) })
        out.add("up" to TableColumn(ctx.getString(R.string.col_net_up), 90.dp, alignEnd = true, pill = { ioPill(it.netUpBps) }) { ioText(it.netUpBps) })
    }
    return out
}
