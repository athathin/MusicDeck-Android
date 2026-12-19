package com.athathin.musicdeck.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.athathin.musicdeck.MainViewModel
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.data.FoundPc
import com.athathin.musicdeck.data.PcLink
import com.athathin.musicdeck.playback.Devices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- devices: where the music plays ----------

/** The devices button (next to the song playing): lit while the music plays on the PC. */
@Composable
internal fun DeviceButton(vm: MainViewModel, onPc: Boolean) {
    IconButton(onClick = { vm.devices = true }) {
        Icon(if (onPc) Icons.Filled.Computer else Icons.Filled.Devices, "Play on another device", tint = if (onPc) Pd.Accent else Pd.Text)
    }
}

/** The devices button and, while the music plays on the PC, its name next to it: one thing to tap. */
@Composable
internal fun DeviceChip(vm: MainViewModel, onPc: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).clickable { vm.devices = true }.padding(start = 12.dp, end = if (onPc) 16.dp else 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(if (onPc) Icons.Filled.Computer else Icons.Filled.Devices, "Play on another device", tint = if (onPc) Pd.Accent else Pd.Text)
            if (onPc) { Spacer(Modifier.width(10.dp)); PlayingOn(13.5) }
        }
    }
}

/** "Playing on <PC>" in the accent colour, under the song. */
@Composable
internal fun PlayingOn(size: Number, modifier: Modifier = Modifier) {
    Text("Playing on ${Devices.pcName}", fontSize = size.toFloat().sp, color = Pd.Accent, fontWeight = FontWeight.Medium, maxLines = 1, modifier = modifier)
}

/** Pick where the music plays: this phone or the paired PC (or pair one first). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesSheet(vm: MainViewModel) {
    val prefs = MusicApp.prefs
    val onPc by Devices.onPc.collectAsState()
    val reachable by Devices.reachable.collectAsState()
    var paired by remember { mutableStateOf(Devices.paired) }
    var pairing by remember { mutableStateOf(false) }
    if (pairing) {
        Layer("Connect to a PC", { pairing = false }) {
            Pairing { address, name, token ->
                prefs.pcAddress = address; prefs.pcName = name; prefs.pcToken = token
                paired = true
                pairing = false
            }
        }
        return
    }
    ModalBottomSheet(onDismissRequest = { vm.devices = false }, containerColor = Pd.Panel) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("Play on", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
            DeviceRow(Icons.Filled.PhoneAndroid, "This phone", null, current = !onPc) { Devices.playHere(); vm.devices = false }
            if (paired) {
                DeviceRow(Icons.Filled.Computer, Devices.pcName,
                    when { onPc -> "Playing here now"; reachable -> "MusicDeck on the PC"; else -> "Not around: is MusicDeck open on it, on the same Wi-Fi?" },
                    current = onPc, enabled = reachable || onPc) { Devices.playOnPc(); vm.devices = false }
                TextButton(onClick = { Devices.forget(); paired = false }, modifier = Modifier.padding(top = 8.dp)) { Text("Forget this PC", color = Pd.Muted) }
            } else {
                DeviceRow(Icons.Filled.Add, "Connect to a PC", "MusicDeck on the PC, on the same Wi-Fi", current = false) { pairing = true }
            }
        }
    }
}

@Composable
private fun DeviceRow(icon: ImageVector, name: String, note: String?, current: Boolean, enabled: Boolean = true, pick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled && !current, onClick = pick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (current) Pd.Accent else if (enabled) Pd.Text else Pd.Muted, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 16.sp, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal, color = if (current) Pd.Accent else if (enabled) Pd.Text else Pd.Muted)
            note?.let { Muted(it, 12.5) }
        }
        if (current) Icon(Icons.Filled.VolumeUp, null, tint = Pd.Accent)
    }
}

@Composable
private fun Pairing(done: (address: String, name: String, token: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<List<FoundPc>?>(null) }
    var picked by remember { mutableStateOf<FoundPc?>(null) }
    var typed by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (isActive && picked == null) {
            found = withContext(Dispatchers.IO) { runCatching { PcLink.discover() }.getOrDefault(emptyList()) }
            delay(3000)
        }
    }
    Card {
        Text("Pair with the PC", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Muted("On the PC: MusicDeck › Settings › Phone: turn it on, and it shows a code. The phone and the PC need to be on the same Wi-Fi.", 13)
    }
    val p = picked
    if (p == null) {
        Card {
            Text("PCs with MusicDeck", fontWeight = FontWeight.Medium)
            val list = found
            when {
                list == null -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Muted("Looking…", 14) }
                list.isEmpty() -> Muted("None found yet (still looking). Is it turned on in the PC's MusicDeck (Settings › Phone)? Or type the PC's address below; that page shows it.", 13, Modifier.padding(top = 6.dp))
                else -> for (pc in list) Row(Modifier.fillMaxWidth().clickable { picked = pc }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Computer, null, tint = Pd.Accent); Spacer(Modifier.width(12.dp))
                    Column { Text(pc.name, fontSize = 15.sp); Muted(pc.address, 12) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(typed, { typed = it.trim() }, label = { Text("PC address") }, singleLine = true, modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = {
                    busy = true
                    scope.launch {
                        try { picked = FoundPc(withContext(Dispatchers.IO) { PcLink.hello(typed) }, typed); problem = null }
                        catch (e: Exception) { problem = "MusicDeck didn't answer at $typed." }
                        busy = false
                    }
                }, enabled = typed.isNotEmpty() && !busy) { Text("Connect") }
            }
            problem?.let { Muted(it, 13, Modifier.padding(top = 6.dp)) }
        }
    } else {
        Card {
            Text("Code from ${p.name}", fontWeight = FontWeight.Medium)
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                textStyle = LocalTextStyle.current.copy(fontSize = 26.sp, fontWeight = FontWeight.SemiBold),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            problem?.let { Muted(it, 13, Modifier.padding(top = 6.dp)) }
            Row(Modifier.padding(top = 10.dp)) {
                Button(onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val token = withContext(Dispatchers.IO) { PcLink.pair(p.address, code) }
                            done(p.address, p.name, token)
                        } catch (e: Exception) { problem = e.message ?: "That didn't work." }
                        busy = false
                    }
                }, enabled = code.length == 6 && !busy) { Text("Pair") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { picked = null; code = ""; problem = null }) { Text("Another PC") }
            }
        }
    }
}

