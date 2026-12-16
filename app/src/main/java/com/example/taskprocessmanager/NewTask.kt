package com.example.taskprocessmanager

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val STORAGE_ROOT = "/storage/emulated/0"

/** Akar penyimpanan dalam bentuk kanonik, dipakai untuk membatasi jalur agar tidak keluar dari sana. */
private val ROOT: String by lazy { runCatching { File(STORAGE_ROOT).canonicalPath }.getOrDefault(STORAGE_ROOT) }

private data class LaunchApp(val pkg: String, val label: String)

private class FileEntry(val file: File, val isDir: Boolean, val size: Long, val modified: Long) {
    val name: String get() = file.name
}

/** Isi sebuah folder (null jika tidak bisa dibaca). Hanya membaca, tidak mengubah apa pun. */
private fun listFolder(dir: File): List<FileEntry>? =
    dir.listFiles()
        ?.map { FileEntry(it, it.isDirectory, if (it.isFile) it.length() else 0L, it.lastModified()) }
        ?.sortedWith(compareByDescending<FileEntry> { it.isDir }.thenBy { it.name.lowercase() })

private fun queryLaunchApps(ctx: Context): List<LaunchApp> {
    val pm = ctx.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
        .map { LaunchApp(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        .filter { it.pkg != ctx.packageName }
        .distinctBy { it.pkg }
        .sortedBy { it.label.lowercase() }
}

/** Jalur A: buka folder di aplikasi File bawaan HP. false jika tidak ada yang bisa membukanya. */
private fun openInFileManager(ctx: Context, relPath: String): Boolean {
    val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$relPath")
    val attempts = listOf(
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR),
        Intent("android.provider.action.BROWSE").setData(uri),
    )
    for (i in attempts) {
        try {
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (e: Exception) {
            // coba cara berikutnya
        }
    }
    return false
}

private fun openFile(ctx: Context, file: File): Boolean = try {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val mime = MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
    ctx.startActivity(
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    true
} catch (e: Exception) {
    false
}

/** Jalur ditulis seperti /./Documents; "/." berarti Penyimpanan Ponsel, "/" daftar awal. */
private fun displayPath(abs: String?): String {
    if (abs == null) return "/"
    val rel = abs.removePrefix(ROOT).trim('/')
    return if (rel.isEmpty()) "/." else "/./$rel"
}

private sealed interface Nav {
    data object Home : Nav
    data class Dir(val path: String) : Nav
    data object Bad : Nav
}

/** Ubah teks alamat menjadi tujuan. Jalur dibatasi di dalam Penyimpanan Ponsel. */
private fun resolve(input: String): Nav {
    val s = input.trim()
    if (s.isEmpty() || s == "/") return Nav.Home
    var rel = s.trimStart('/')
    rel = if (rel == ".") "" else rel.removePrefix("./")
    val f = try {
        File(ROOT, rel).canonicalFile
    } catch (e: Exception) {
        return Nav.Bad
    }
    val p = f.path
    if (p != ROOT && !p.startsWith("$ROOT/")) return Nav.Bad
    return if (f.isDirectory) Nav.Dir(p) else Nav.Bad
}

/** Ikon sesuai jenis file; .so memakai roda gigi sistem, ekstensi tak dikenal memakai ikon tanda tanya gelap. */
private fun fileIconRes(name: String): Int = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif" -> R.drawable.ic_file_image
    "mp3", "m4a", "wav", "ogg", "flac", "aac", "opus", "amr" -> R.drawable.ic_file_music
    "mp4", "mkv", "avi", "mov", "webm", "3gp" -> R.drawable.ic_file_video
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "rtf", "csv" -> R.drawable.ic_file_doc
    "zip", "rar", "7z", "tar", "gz" -> R.drawable.ic_file_archive
    "apk", "apks", "xapk" -> R.drawable.ic_file_apk
    "txt" -> R.drawable.ic_file_txt
    "so" -> R.drawable.ic_system
    else -> R.drawable.ic_file_unknown
}

/** Tugas Baru: membuka aplikasi atau folder. Tidak mengubah sistem; tab Folder bisa dikunci. */
@Composable
fun NewTaskDialog(ui: UiState, vm: MonitorViewModel, auth: AuthController, onClose: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.new_task), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text(stringResource(R.string.nt_close)) }
                }
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.nt_tab_apps)) })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.nt_tab_folders)) })
                }
                if (tab == 0) AppsTab(ui, vm, onClose) else FolderTab(ui, auth)
            }
        }
    }
}

@Composable
private fun AppsTab(ui: UiState, vm: MonitorViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val apps by produceState<List<LaunchApp>>(emptyList()) {
        value = withContext(Dispatchers.IO) { queryLaunchApps(ctx) }
    }
    var query by remember { mutableStateOf("") }
    val shown = remember(apps, query, ui.customLabels) {
        val q = query.trim().lowercase()
        apps.filter { q.isEmpty() || it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q) }
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            label = { Text(stringResource(R.string.nt_search)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.pkg }) { app ->
                val name = ui.customLabels[app.pkg] ?: app.label
                val frozen = ui.modes[app.pkg] == Modes.FROZEN
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            val intent = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
                            val ok = try {
                                if (intent == null) {
                                    false
                                } else {
                                    ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    true
                                }
                            } catch (e: Exception) {
                                false
                            }
                            if (ok) {
                                onClose()
                            } else {
                                Toast.makeText(ctx, ctx.getString(R.string.nt_launch_failed, name), Toast.LENGTH_LONG).show()
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(app.pkg, vm.resolver, 36.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (frozen) "$name  [" + stringResource(Modes.shortRes(Modes.FROZEN)) + "]" else name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                        )
                        Text(
                            app.pkg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

/** Tab Folder: verifikasi dulu (bila saklar Buka Folder hidup), lalu penjelajah langsung. */
@Composable
private fun FolderTab(ui: UiState, auth: AuthController) {
    var verified by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { auth.guard(LockKind.FOLDER) { verified = true } }

    if (verified) {
        FolderBrowser(ui)
    } else {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.nt_folder_locked), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { auth.guard(LockKind.FOLDER) { verified = true } }) {
                Text(stringResource(R.string.nt_unlock_folder))
            }
        }
    }
}

/**
 * Penjelajah folder di dalam aplikasi, hanya baca (tanpa hapus, pindah, atau ganti nama).
 * Awalnya hanya "Penyimpanan Ponsel". Kolom alamat memakai penulisan /./ dan bisa diketik lalu Enter.
 */
@Composable
private fun FolderBrowser(ui: UiState) {
    val ctx = LocalContext.current
    var path by remember { mutableStateOf<String?>(null) } // null = daftar awal
    var error by remember { mutableStateOf<String?>(null) }
    var addr by remember(path) { mutableStateOf(displayPath(path)) }
    var dataRel by remember { mutableStateOf<String?>(null) } // non-null = sedang di /data.app/view/

    fun go() {
        if (addr.trim().startsWith(DataView.ADDR)) {
            val r = DataView.relOf(ctx, addr)
            if (r != null) { dataRel = r; error = null } else error = ctx.getString(R.string.nt_path_invalid, addr.trim())
            return
        }
        when (val n = resolve(addr)) {
            Nav.Home -> { path = null; error = null }
            is Nav.Dir -> { path = n.path; error = null }
            Nav.Bad -> error = ctx.getString(R.string.nt_path_invalid, addr.trim())
        }
    }

    fun openFm(abs: String) {
        val rel = abs.removePrefix(ROOT).trim('/')
        if (!openInFileManager(ctx, rel)) {
            Toast.makeText(ctx, ctx.getString(R.string.nt_fm_failed), Toast.LENGTH_LONG).show()
        }
    }

    val dr = dataRel
    if (dr != null) {
        DataBrowser(dr, onHome = { dataRel = null; path = null; error = null })
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val cur = path
                    if (cur != null) {
                        val parent = File(cur).parent
                        path = if (cur == ROOT || parent == null) null else parent
                        error = null
                    }
                },
                enabled = path != null,
            ) { Text(stringResource(R.string.nt_up)) }
            OutlinedTextField(
                value = addr,
                onValueChange = { addr = it },
                singleLine = true,
                label = { Text(stringResource(R.string.nt_addr_label)) },
                isError = error != null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.weight(1f),
            )
        }
        error?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))

        val cur = path
        if (cur == null) {
            EntryRow(
                iconRes = R.drawable.ic_folder,
                title = stringResource(R.string.nt_phone_storage),
                subtitle = "/.",
                onClick = { path = ROOT },
                onOpenInFm = { openFm(ROOT) },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            EntryRow(
                iconRes = R.drawable.ic_folder,
                title = stringResource(R.string.data_row),
                subtitle = "${DataView.ADDR}/",
                onClick = { dataRel = "" },
                onOpenInFm = null,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        } else if (!ui.logPermission) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nt_need_access), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { openAllFilesAccess(ctx) }) { Text(stringResource(R.string.perm_enable)) }
            }
        } else {
            FolderListing(cur, onEnter = { path = it }, onOpenInFm = ::openFm)
        }
    }
}

private class Listing(val entries: List<FileEntry>?)

@Composable
private fun FolderListing(path: String, onEnter: (String) -> Unit, onOpenInFm: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val listing by produceState<Listing?>(null, path) {
        value = null
        value = withContext(Dispatchers.IO) { Listing(listFolder(File(path))) }
    }
    val l = listing
    val entries = l?.entries

    // Perbarui Mini Aplikasi: pilih aplikasi -> konfirmasi -> (bila berkas sama dengan aplikasi lain) tanya lagi
    var updFile by remember { mutableStateOf<File?>(null) }
    var updApp by remember { mutableStateOf<MiniApp?>(null) }
    var updOther by remember { mutableStateOf<String?>(null) }
    fun runUpdate(force: Boolean) {
        val f = updFile ?: return
        val a = updApp ?: return
        scope.launch {
            val r = withContext(Dispatchers.IO) { MiniApps.update(ctx, a.code, f, force) }
            when (r) {
                MiniUpdate.Ok -> { Toast.makeText(ctx, ctx.getString(R.string.mini_update_ok, a.name), Toast.LENGTH_LONG).show(); updFile = null; updApp = null; updOther = null }
                MiniUpdate.Same -> { Toast.makeText(ctx, ctx.getString(R.string.mini_update_same), Toast.LENGTH_LONG).show(); updFile = null; updApp = null }
                is MiniUpdate.Other -> updOther = r.name
                MiniUpdate.NoAccess -> Toast.makeText(ctx, ctx.getString(R.string.mini_no_access), Toast.LENGTH_LONG).show()
                MiniUpdate.Failed -> { Toast.makeText(ctx, ctx.getString(R.string.mini_update_fail), Toast.LENGTH_LONG).show(); updFile = null; updApp = null }
            }
        }
    }
    val uf = updFile
    if (uf != null) {
        val apps = remember(uf) { MiniApps.list() }
        val ua = updApp
        val uo = updOther
        when {
            uo != null -> AlertDialog(
                onDismissRequest = { updOther = null; updApp = null },
                title = { Text(stringResource(R.string.mini_update)) },
                text = { Text(stringResource(R.string.mini_update_other, uo)) },
                confirmButton = { TextButton(onClick = { updOther = null; runUpdate(true) }) { Text(stringResource(R.string.mini_update_go)) } },
                dismissButton = { TextButton(onClick = { updOther = null; updApp = null }) { Text(stringResource(R.string.close)) } },
            )
            ua != null -> AlertDialog(
                onDismissRequest = { updApp = null },
                title = { Text(stringResource(R.string.mini_update)) },
                text = { Text(stringResource(R.string.mini_update_confirm, ua.name, uf.name)) },
                confirmButton = { TextButton(onClick = { runUpdate(false) }) { Text(stringResource(R.string.mini_update_go)) } },
                dismissButton = { TextButton(onClick = { updApp = null }) { Text(stringResource(R.string.close)) } },
            )
            else -> AlertDialog(
                onDismissRequest = { updFile = null },
                title = { Text(stringResource(R.string.mini_update_pick)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (apps.isEmpty()) Text(stringResource(R.string.mini_empty))
                        for (a in apps) TextButton(onClick = { updApp = a }) { Text(a.name) }
                    }
                },
                confirmButton = { TextButton(onClick = { updFile = null }) { Text(stringResource(R.string.close)) } },
            )
        }
    }
    when {
        l == null -> Text(stringResource(R.string.loading_data), modifier = Modifier.padding(16.dp))
        entries == null -> Text(stringResource(R.string.nt_unreadable), modifier = Modifier.padding(16.dp))
        entries.isEmpty() -> Text(stringResource(R.string.nt_empty), modifier = Modifier.padding(16.dp))
        else -> {
            val df = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
            LazyColumn(Modifier.fillMaxSize()) {
                items(entries, key = { it.name }) { e ->
                    EntryRow(
                        iconRes = if (e.isDir) R.drawable.ic_folder else fileIconRes(e.name),
                        title = e.name,
                        subtitle = (if (e.isDir) "" else Formatter.formatShortFileSize(ctx, e.size) + " · ") +
                            df.format(Date(e.modified)),
                        onClick = {
                            if (e.isDir) {
                                onEnter(e.file.path)
                            } else if (!openFile(ctx, e.file)) {
                                Toast.makeText(ctx, ctx.getString(R.string.nt_file_failed, e.name), Toast.LENGTH_LONG).show()
                            }
                        },
                        onOpenInFm = if (e.isDir) ({ onOpenInFm(e.file.path) }) else null,
                        onMakeApp = if (!e.isDir && (e.name.endsWith(".html", true) || e.name.endsWith(".htm", true) || e.name.endsWith(".packhtml", true))) ({
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { MiniApps.create(ctx, e.file) }
                                when (r) {
                                    is MiniResult.Created -> {
                                        Toast.makeText(ctx, ctx.getString(R.string.mini_created, r.app.name), Toast.LENGTH_SHORT).show()
                                        MiniApps.launch(ctx, r.app)
                                    }
                                    MiniResult.NoAccess -> Toast.makeText(ctx, ctx.getString(R.string.mini_no_access), Toast.LENGTH_LONG).show()
                                    MiniResult.TooMany -> Toast.makeText(ctx, ctx.getString(R.string.mini_too_many), Toast.LENGTH_LONG).show()
                                    MiniResult.Failed -> Toast.makeText(ctx, ctx.getString(R.string.mini_fail), Toast.LENGTH_LONG).show()
                                }
                            }
                        }) else null,
                        onUpdateApp = if (!e.isDir && (e.name.endsWith(".html", true) || e.name.endsWith(".htm", true) || e.name.endsWith(".packhtml", true))) ({
                            updFile = e.file
                        }) else null,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

/** Satu baris folder atau file. Pilihan "Buka di File" tersembunyi: tekan lama atau titik tiga. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(
    iconRes: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onOpenInFm: (() -> Unit)?,
    onMakeApp: (() -> Unit)? = null,
    onUpdateApp: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = { if (onOpenInFm != null || onMakeApp != null || onUpdateApp != null) menu = true })
            .padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(painterResource(iconRes), contentDescription = null, modifier = Modifier.size(36.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (onOpenInFm != null || onMakeApp != null || onUpdateApp != null) {
            Box {
                IconButton(onClick = { menu = true }) {
                    Image(painterResource(R.drawable.ic_more), contentDescription = null, modifier = Modifier.size(22.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (onOpenInFm != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.nt_open_fm)) },
                            onClick = {
                                menu = false
                                onOpenInFm()
                            },
                        )
                    }
                    if (onMakeApp != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mini_make)) },
                            onClick = {
                                menu = false
                                onMakeApp()
                            },
                        )
                    }
                    if (onUpdateApp != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mini_update)) },
                            onClick = {
                                menu = false
                                onUpdateApp()
                            },
                        )
                    }
                }
            }
        }
    }
}


/** Penjelajah data privat TPM (/data.app/view/): hanya baca; isi sensitif disembunyikan. */
@Composable
private fun DataBrowser(startRel: String, onHome: () -> Unit) {
    val ctx = LocalContext.current
    var rel by remember { mutableStateOf(startRel) }
    var addr by remember(rel) { mutableStateOf(DataView.display(rel)) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }

    fun go() {
        val t = addr.trim()
        if (t == "/" || t.isEmpty()) { onHome(); return }
        val r = DataView.relOf(ctx, t)
        if (r != null) { rel = r; error = null } else error = ctx.getString(R.string.nt_path_invalid, t)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = { error = null; if (rel.isEmpty()) onHome() else rel = DataView.parent(rel) }) {
                Text(stringResource(R.string.nt_up))
            }
            OutlinedTextField(
                value = addr,
                onValueChange = { addr = it },
                singleLine = true,
                label = { Text(stringResource(R.string.nt_addr_label)) },
                isError = error != null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.weight(1f),
            )
        }
        error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
        }
        Text(
            stringResource(R.string.data_readonly),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        )
        HorizontalDivider(Modifier.padding(top = 4.dp))

        val entries by produceState<List<DataView.Entry>?>(null, rel) {
            value = null
            value = withContext(Dispatchers.IO) { DataView.list(ctx, rel) }
        }
        val l = entries
        when {
            l == null -> Text(stringResource(R.string.loading_data), modifier = Modifier.padding(16.dp))
            l.isEmpty() -> Text(stringResource(R.string.nt_empty), modifier = Modifier.padding(16.dp))
            else -> {
                val df = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(l, key = { it.rel }) { e ->
                        val hid = !e.isDir && DataView.hidden(e.rel)
                        EntryRow(
                            iconRes = if (e.isDir) R.drawable.ic_folder else fileIconRes(e.name),
                            title = e.name,
                            subtitle = (if (e.isDir) "" else Formatter.formatShortFileSize(ctx, e.size) + " · ") +
                                df.format(Date(e.modified)) + (if (hid) " · " + ctx.getString(R.string.data_hidden_tag) else ""),
                            onClick = {
                                if (e.isDir) {
                                    rel = e.rel
                                } else if (hid) {
                                    Toast.makeText(ctx, ctx.getString(R.string.data_hidden), Toast.LENGTH_SHORT).show()
                                } else {
                                    scopeLaunchPreview(ctx, e) { preview = it }
                                }
                            },
                            onOpenInFm = null,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }

    val pv = preview
    if (pv != null) {
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(pv.first, maxLines = 1) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(pv.second, style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    if (pv.third) Text(stringResource(R.string.data_truncated), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { preview = null }) { Text(stringResource(R.string.close)) } },
        )
    }
}

/** Baca pratinjau di thread latar; hasil null -> beri tahu tidak bisa dipratinjau. */
private fun scopeLaunchPreview(ctx: Context, e: DataView.Entry, set: (Triple<String, String, Boolean>?) -> Unit) {
    val h = android.os.Handler(android.os.Looper.getMainLooper())
    Thread {
        val r = DataView.preview(ctx, e.rel)
        h.post {
            if (r == null) Toast.makeText(ctx, ctx.getString(R.string.data_nopreview), Toast.LENGTH_SHORT).show()
            else set(Triple(e.name, r.first, r.second))
        }
    }.start()
}
