package com.example.taskprocessmanager

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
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
import kotlinx.coroutines.withContext

private const val STORAGE_ROOT = "/storage/emulated/0"
private val FOLDER_SHORTCUTS = listOf("Documents", "Download", "DCIM", "Pictures", "Music", "Movies")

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

/** Jalur B ditulis seperti /./Documents; "." berarti penyimpanan internal. */
private fun displayPath(abs: String): String {
    val rel = abs.removePrefix(STORAGE_ROOT).trim('/')
    return if (rel.isEmpty()) "/." else "/./$rel"
}

/** Tugas Baru: membuka aplikasi atau folder. Tidak mengubah sistem; membuka folder bisa dikunci. */
@Composable
fun NewTaskDialog(ui: UiState, vm: MonitorViewModel, auth: AuthController, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var browsePath by remember { mutableStateOf<String?>(null) }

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
                if (tab == 0) {
                    AppsTab(ui, vm, onClose)
                } else {
                    val path = browsePath
                    if (path == null) {
                        FoldersTab(auth, onBrowse = { browsePath = it })
                    } else {
                        FolderBrowser(ui, path, onNavigate = { browsePath = it }, onExit = { browsePath = null })
                    }
                }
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

@Composable
private fun FoldersTab(auth: AuthController, onBrowse: (String) -> Unit) {
    val ctx = LocalContext.current
    var custom by remember { mutableStateOf("") }

    fun openA(rel: String) = auth.guard(LockKind.FOLDER) {
        if (!openInFileManager(ctx, rel)) {
            Toast.makeText(ctx, ctx.getString(R.string.nt_fm_failed), Toast.LENGTH_LONG).show()
            onBrowse(if (rel.isEmpty()) STORAGE_ROOT else "$STORAGE_ROOT/$rel")
        }
    }

    fun openB(rel: String) = auth.guard(LockKind.FOLDER) {
        onBrowse(if (rel.isEmpty()) STORAGE_ROOT else "$STORAGE_ROOT/$rel")
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        Text(
            stringResource(R.string.nt_folder_note),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        FOLDER_SHORTCUTS.forEach { name ->
            FolderRow(name, stringResource(R.string.nt_folder_a_hint)) { openA(name) }
            FolderRow("/./$name", stringResource(R.string.nt_folder_b_hint)) { openB(name) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        Text(
            stringResource(R.string.nt_custom_path),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
        )
        OutlinedTextField(
            value = custom,
            onValueChange = { custom = it },
            singleLine = true,
            label = { Text("Android/media") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { openA(custom.trim().trim('/')) }) { Text(stringResource(R.string.nt_open_fm)) }
            OutlinedButton(onClick = { openB(custom.trim().trim('/')) }) { Text(stringResource(R.string.nt_open_here)) }
        }
    }
}

@Composable
private fun FolderRow(title: String, hint: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Jalur B: penjelajah folder di dalam aplikasi, hanya baca (tanpa hapus, pindah, atau ganti nama). */
@Composable
private fun FolderBrowser(ui: UiState, path: String, onNavigate: (String) -> Unit, onExit: () -> Unit) {
    val ctx = LocalContext.current
    val atRoot = path.trimEnd('/') == STORAGE_ROOT || !path.startsWith(STORAGE_ROOT)

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { File(path).parent?.let { onNavigate(it) } },
                enabled = !atRoot,
            ) { Text(stringResource(R.string.nt_up)) }
            OutlinedButton(onClick = onExit) { Text(stringResource(R.string.nt_back_to_list)) }
        }
        Text(
            displayPath(path),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        HorizontalDivider()

        if (!ui.logPermission) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nt_need_access), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { openAllFilesAccess(ctx) }) { Text(stringResource(R.string.perm_enable)) }
            }
            return@Column
        }

        val listing by produceState<List<FileEntry>?>(null, path) {
            value = null
            value = withContext(Dispatchers.IO) { listFolder(File(path)) ?: emptyList() }
        }
        val unreadable by produceState(false, path) {
            value = withContext(Dispatchers.IO) { File(path).listFiles() == null }
        }
        val list = listing
        when {
            list == null -> Text(stringResource(R.string.loading_data), modifier = Modifier.padding(16.dp))
            unreadable -> Text(stringResource(R.string.nt_unreadable), modifier = Modifier.padding(16.dp))
            list.isEmpty() -> Text(stringResource(R.string.nt_empty), modifier = Modifier.padding(16.dp))
            else -> {
                val df = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(list, key = { it.name }) { e ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (e.isDir) {
                                        onNavigate(e.file.path)
                                    } else if (!openFile(ctx, e.file)) {
                                        Toast.makeText(ctx, ctx.getString(R.string.nt_file_failed, e.name), Toast.LENGTH_LONG).show()
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (e.isDir) "📁" else "📄", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                                Text(
                                    (if (e.isDir) "" else Formatter.formatShortFileSize(ctx, e.size) + " · ") +
                                        df.format(Date(e.modified)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}
