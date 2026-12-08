package com.example.taskprocessmanager

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Pengaturan → Kamus Aplikasi: daftar sub-menu. */
@Composable
fun DictionaryMenu(onOpen: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.set_dict), style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.dict_desc_info), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.dict_menu_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private class DictEntry(val key: String, val desc: String?, val info: String?)

/** Pengaturan → Kamus Aplikasi → Deskripsi & Informasi: entri buatan pengguna. */
@Composable
fun DictionaryScreen(ui: UiState, vm: MonitorViewModel) {
    val entries = (ui.customLabels.keys + ui.customInfo.keys).distinct()
        .map { DictEntry(it, ui.customLabels[it], ui.customInfo[it]) }
        .sortedBy { (it.desc ?: it.key).lowercase() }

    var editing by remember { mutableStateOf<DictEntry?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<DictEntry?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.dict_desc_info),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { adding = true }) { Text(stringResource(R.string.dict_add)) }
        }
        if (entries.isEmpty()) {
            Text(
                stringResource(R.string.dict_empty),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(entries, key = { it.key }) { e ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(e.desc ?: e.key, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        e.key,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    e.info?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        OutlinedButton(onClick = { editing = e }) { Text(stringResource(R.string.dict_edit)) }
                        OutlinedButton(onClick = { deleting = e }) { Text(stringResource(R.string.dict_delete)) }
                    }
                }
                HorizontalDivider()
            }
            item {
                Text(
                    stringResource(R.string.dict_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }

    if (adding) {
        DictEntryDialog(ui, null, onDismiss = { adding = false }) { k, d, i ->
            vm.setDictEntry(k, d, i)
            adding = false
        }
    }
    editing?.let { e ->
        DictEntryDialog(ui, e, onDismiss = { editing = null }) { k, d, i ->
            vm.setDictEntry(k, d, i)
            editing = null
        }
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.dict_delete_title)) },
            text = { Text(stringResource(R.string.dict_delete_body, e.desc ?: e.key)) },
            confirmButton = {
                TextButton(onClick = { vm.deleteDictEntry(e.key); deleting = null }) {
                    Text(stringResource(R.string.dict_delete))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.menu_cancel)) } },
        )
    }
}

@Composable
private fun DictEntryDialog(
    ui: UiState,
    entry: DictEntry?,
    onDismiss: () -> Unit,
    onSave: (key: String, desc: String, info: String) -> Unit,
) {
    var target by remember { mutableStateOf(entry?.key ?: "") }
    var desc by remember { mutableStateOf(entry?.desc ?: "") }
    var info by remember { mutableStateOf(entry?.info ?: "") }

    val suggestions = if (entry == null && target.isNotBlank()) {
        val q = target.trim().lowercase()
        ui.processes.asSequence()
            .filter { !it.isGroup }
            .distinctBy { it.labelKey }
            .filter { it.labelKey.lowercase().contains(q) || (it.label ?: "").lowercase().contains(q) || it.name.lowercase().contains(q) }
            .filter { it.labelKey != target.trim() }
            .take(5)
            .toList()
    } else {
        emptyList()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (entry == null) R.string.dict_add else R.string.dict_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = target,
                    onValueChange = { if (entry == null && it.length <= 120) target = it },
                    enabled = entry == null,
                    singleLine = true,
                    label = { Text(stringResource(R.string.dict_target)) },
                )
                if (entry == null) {
                    if (suggestions.isEmpty()) {
                        Text(stringResource(R.string.dict_target_hint), style = MaterialTheme.typography.bodySmall)
                    }
                    suggestions.forEach { p ->
                        Text(
                            (p.label?.let { "$it · " } ?: "") + p.labelKey,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().clickable { target = p.labelKey }.padding(vertical = 4.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = desc,
                    onValueChange = { if (it.length <= MonitorViewModel.MAX_LABEL_LENGTH) desc = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.dict_desc)) },
                )
                OutlinedTextField(
                    value = info,
                    onValueChange = { if (it.length <= MonitorViewModel.MAX_INFO_LENGTH) info = it },
                    minLines = 2,
                    maxLines = 5,
                    label = { Text(stringResource(R.string.dict_info)) },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(target.trim(), desc, info) },
                enabled = target.isNotBlank() && (desc.isNotBlank() || info.isNotBlank()),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.menu_cancel)) } },
    )
}
