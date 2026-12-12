package com.athathin.musicdeck.ui

import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import java.io.File

/**
 * Picking a folder on the phone (internal storage or an SD card): walk in, go up, make a new one, use the one shown. The app
 * has "All files access", so it reads folders directly.
 */
@Composable
fun FolderPicker(title: String, start: File, suggest: String?, onPick: (File) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val roots = remember {
        val primary = Environment.getExternalStorageDirectory()
        val others = context.getExternalFilesDirs(null).filterNotNull().map { File(it.absolutePath.substringBefore("/Android/")) }
        (listOf(primary) + others).distinctBy { it.absolutePath }
    }
    fun rootOf(f: File) = roots.firstOrNull { f.absolutePath == it.absolutePath || f.absolutePath.startsWith(it.absolutePath + "/") }
    var dir by remember {
        var d: File? = start
        while (d != null && !d.isDirectory) d = d.parentFile
        mutableStateOf(if (d != null && rootOf(d) != null) d else roots.first())
    }
    var refresh by remember { mutableStateOf(0) }
    var naming by remember { mutableStateOf(false) }
    val root = rootOf(dir) ?: roots.first()
    val subs = remember(dir, refresh) {
        // hidden folders and the apps' own (Android/) aren't offered
        dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") && !(it.name == "Android" && it.parentFile?.absolutePath == root.absolutePath) }
            ?.sortedBy { it.name.lowercase() }.orEmpty()
    }
    val shown = dir.absolutePath.removePrefix(root.absolutePath).trimStart('/')
    val rootName = if (root == roots.first()) "Phone" else "SD card"

    // a full-screen layer over the app (a Dialog window here laid out past the gesture bar on Android 15+)
    androidx.activity.compose.BackHandler { if (dir.absolutePath == root.absolutePath) onCancel() else dir = dir.parentFile ?: root }
    run {
        Surface(color = Pd.Background, modifier = Modifier.fillMaxSize().clickable(enabled = false) {}) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                    IconButton(onClick = {
                        if (dir.absolutePath == root.absolutePath) onCancel() else dir = dir.parentFile ?: root
                    }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up") }
                    Column(Modifier.weight(1f)) {
                        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (shown.isEmpty()) rootName else "$rootName / $shown", color = Pd.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { naming = true }) { Icon(Icons.Filled.CreateNewFolder, "New folder") }
                }
                if (roots.size > 1) Row(Modifier.padding(horizontal = 12.dp)) {
                    for (r in roots) TextButton(onClick = { dir = r }) {
                        Icon(Icons.Filled.SdCard, null)
                        Spacer(Modifier.width(4.dp))
                        Text(if (r == roots.first()) "Phone" else "SD card", color = if (r == root) Pd.Text else Pd.Muted)
                    }
                }
                HorizontalDivider(color = Pd.Line)
                LazyColumn(Modifier.weight(1f)) {
                    if (subs.isEmpty()) item { Text("No folders in here.", color = Pd.Muted, modifier = Modifier.padding(20.dp)) }
                    items(subs, key = { it.absolutePath }) { f ->
                        Row(Modifier.fillMaxWidth().clickable { dir = f }.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Folder, null, tint = Pd.AccentSoft)
                            Spacer(Modifier.width(16.dp))
                            Text(f.name, color = Pd.Text, fontSize = 15.sp)
                        }
                    }
                }
                HorizontalDivider(color = Pd.Line)
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onCancel) { Text("Cancel", color = Pd.Muted) }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { onPick(dir) }, enabled = dir.absolutePath != root.absolutePath) { Text("Use this folder") }
                }
            }
        }
    }

    if (naming) {
        var name by remember { mutableStateOf(suggest?.takeIf { !File(dir, it).exists() } ?: "") }
        AlertDialog(
            onDismissRequest = { naming = false },
            containerColor = Pd.Panel,
            title = { Text("New folder") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.replace("/", "") }, singleLine = true, label = { Text("Name") }) },
            confirmButton = {
                TextButton(onClick = {
                    val made = File(dir, name.trim())
                    if (name.isNotBlank() && (made.isDirectory || made.mkdirs())) {
                        dir = made
                        refresh++
                    }
                    naming = false
                }) { Text("Make") }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } },
        )
    }
}
