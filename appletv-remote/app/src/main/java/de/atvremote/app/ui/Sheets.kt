package de.atvremote.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.atvremote.app.AtvDevice
import de.atvremote.app.ConnState
import de.atvremote.app.RemoteViewModel

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Palette.text, unfocusedTextColor = Palette.text,
    focusedBorderColor = Palette.accentA, unfocusedBorderColor = Palette.stroke,
    focusedLabelColor = Palette.accentA, unfocusedLabelColor = Palette.textDim,
    cursorColor = Palette.accentA,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesSheet(vm: RemoteViewModel, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var manual by remember { mutableStateOf(false) }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("49153") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = Color(0xFF12151D),
        contentColor = Palette.text,
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.stroke)) },
    ) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Apple TV auswählen", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("Handy und Apple TV müssen im selben WLAN sein", color = Palette.textDim, fontSize = 13.sp)
                }
                IconButton(onClick = { vm.rescan() }) { Icon(Icons.Rounded.Refresh, "Neu suchen", tint = Palette.text) }
            }
            Spacer(Modifier.height(16.dp))
            if (vm.devices.isEmpty()) {
                Row(
                    Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Palette.accentA, strokeWidth = 2.dp)
                    Spacer(Modifier.width(14.dp))
                    Text("Suche im Netzwerk …", color = Palette.textDim)
                }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.height((vm.devices.size.coerceAtMost(5) * 82).dp)) {
                items(vm.devices, key = { it.key }) { d ->
                    DeviceRow(d, selected = vm.current?.key == d.key, paired = d.key in vm.pairedKeys) {
                        vm.select(d); onDismiss()
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = { manual = !manual }) {
                Text(if (manual) "Manuelle Verbindung ausblenden" else "IP-Adresse manuell eingeben", color = Palette.accentA)
            }
            if (manual) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(host, { host = it }, label = { Text("IP-Adresse") }, singleLine = true,
                        colors = fieldColors(), modifier = Modifier.weight(2f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
                        colors = fieldColors(), modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                Text("Den Port findest du z. B. mit einer Bonjour-App (Dienst _companion-link._tcp).",
                    color = Palette.textDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(10.dp))
                GradientButton("Verbinden", enabled = host.isNotBlank() && port.isNotBlank()) {
                    vm.connectManual(host, port.toIntOrNull() ?: 49153); onDismiss()
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(d: AtvDevice, selected: Boolean, paired: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(18.dp), selected)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                .background(if (d.isAppleTv) Palette.accent else androidx.compose.ui.graphics.SolidColor(Palette.surfaceHi)),
            contentAlignment = Alignment.Center
        ) { Icon(if (d.isAppleTv) Icons.Rounded.Tv else Icons.Rounded.Computer, null, tint = Color.White) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(d.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Palette.text)
            Text("${d.modelLabel} · ${d.host}", color = Palette.textDim, fontSize = 12.sp)
        }
        if (paired) Text("Gekoppelt", color = Palette.ok, fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp))
        if (selected) Icon(Icons.Rounded.CheckCircle, null, tint = Palette.accentA)
    }
}

@Composable
fun GradientButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, disabledContainerColor = Color.Transparent),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().height(52.dp)
    ) {
        Box(
            Modifier.fillMaxWidth().height(52.dp)
                .background(if (enabled) Palette.accent else androidx.compose.ui.graphics.SolidColor(Palette.surface), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) { Text(text, color = if (enabled) Color.White else Palette.textDim, fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
    }
}

/** Dialog for the 4-digit code that the Apple TV shows on screen (remote pairing). */
@Composable
fun PinDialog(vm: RemoteViewModel) {
    if (vm.state != ConnState.AwaitingPin) return
    PinEntryDialog(
        title = "Code eingeben",
        text = "Auf „${vm.current?.name ?: "Apple TV"}“ wird jetzt ein 4-stelliger Code angezeigt. " +
            "Dein Handy erscheint dort als „${vm.deviceName}“.",
        busy = vm.pinBusy, error = vm.pinError,
        onSubmit = { vm.submitPin(it) }, onCancel = { vm.cancelPairing() },
    )
}

/** Same dialog for AirPlay pairing (needed when AirPlay is restricted on the Apple TV). */
@Composable
fun AirPlayPinDialog(name: String) {
    if (de.atvremote.app.cast.CastController.state !is de.atvremote.app.cast.CastState.NeedPin) return
    PinEntryDialog(
        title = "AirPlay-Code",
        text = "Zum Abspielen will das Apple TV einmalig einen Code. Er wird jetzt auf dem Fernseher angezeigt. " +
            "Dein Handy erscheint als „$name“.",
        busy = de.atvremote.app.cast.CastController.pinBusy,
        error = de.atvremote.app.cast.CastController.pinError,
        onSubmit = { de.atvremote.app.cast.CastController.submitPin(it) },
        onCancel = { de.atvremote.app.cast.CastController.cancelPin() },
    )
}

@Composable
fun PinEntryDialog(
    title: String, text: String, busy: Boolean, error: String?,
    onSubmit: (String) -> Unit, onCancel: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(error) { if (error != null) pin = "" }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(150)
            runCatching { focus.requestFocus() }
        }
        Column(
            Modifier
                .padding(24.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF151925))
                .border(1.dp, Palette.stroke, RoundedCornerShape(28.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(Palette.accent), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Lock, null, tint = Color.White)
            }
            Spacer(Modifier.height(16.dp))
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Palette.text)
            Spacer(Modifier.height(8.dp))
            Text(text, color = Palette.textDim, fontSize = 14.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(22.dp))
            BasicTextField(
                value = pin,
                onValueChange = { v ->
                    val digits = v.filter(Char::isDigit).take(4)
                    pin = digits
                    if (digits.length == 4 && !busy) onSubmit(digits)
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.focusRequester(focus),
                decorationBox = {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        repeat(4) { i ->
                            val ch = pin.getOrNull(i)
                            val active = i == pin.length
                            Box(
                                Modifier.size(58.dp, 68.dp).clip(RoundedCornerShape(16.dp))
                                    .background(Palette.surface)
                                    .border(if (active) 2.dp else 1.dp, if (active) Palette.accentA else Palette.stroke, RoundedCornerShape(16.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(ch?.toString() ?: "", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                            }
                        }
                    }
                }
            )
            Spacer(Modifier.height(14.dp))
            when {
                busy -> CircularProgressIndicator(Modifier.size(22.dp), color = Palette.accentA, strokeWidth = 2.dp)
                error != null -> Text("$error. Auf dem TV erscheint gleich ein neuer Code.", color = Palette.err, fontSize = 13.sp, textAlign = TextAlign.Center)
                else -> Spacer(Modifier.height(22.dp))
            }
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onCancel) { Text("Abbrechen", color = Palette.textDim) }
        }
    }
}
