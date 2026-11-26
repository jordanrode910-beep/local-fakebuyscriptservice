package de.atvremote.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.atvremote.app.RemoteViewModel
import kotlin.random.Random

@Composable
fun SettingsScreen(vm: RemoteViewModel, onBack: () -> Unit) {
    var name by remember { mutableStateOf(vm.deviceName) }
    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp).clip(CircleShape).glass(CircleShape)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück", tint = Palette.text)
            }
            Spacer(Modifier.width(14.dp))
            Text("Einstellungen", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Palette.text)
        }

        Section("Gerätename") {
            OutlinedTextField(
                name, { name = it.take(40); vm.updateDeviceName(name) },
                label = { Text("Name auf dem Apple TV") }, singleLine = true,
                colors = fieldColors(), modifier = Modifier.fillMaxWidth()
            )
            Hint("So erscheint dein Handy beim Koppeln und unter Einstellungen › Fernbedienungen und Geräte auf dem Apple TV.")
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { vm.repairWithNewName(); onBack() }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                Text("Mit diesem Namen neu koppeln", color = Palette.accentA)
            }
            Hint("Bereits gekoppelte Apple TVs merken sich den alten Namen. Hiermit koppelst du dich als neues Gerät mit dem neuen Namen.")
        }

        Section("Gekoppelte Apple TVs") {
            if (vm.pairedKeys.isEmpty()) Hint("Noch keine. Wähle oben auf dem Startbildschirm ein Apple TV aus.")
            vm.pairedKeys.forEach { key ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Tv, null, tint = Palette.accentA)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(key, color = Palette.text, fontWeight = FontWeight.SemiBold)
                        vm.pairedAs(key)?.let { Text("als „$it“", color = Palette.textDim, fontSize = 12.sp) }
                    }
                    IconButton(onClick = { vm.forget(key) }) { Icon(Icons.Rounded.Delete, "Entfernen", tint = Palette.err) }
                }
            }
        }

        Section("Infrarot") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (vm.irAvailable) Palette.ok else Palette.err)
                Text(
                    if (vm.irAvailable) "  IR-Sender gefunden" else "  Dieses Handy hat keinen IR-Sender",
                    color = Palette.text, fontSize = 14.sp
                )
            }
            Spacer(Modifier.height(14.dp))
            Text("Fernbedienungs-ID", color = Palette.textDim, fontSize = 13.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.updateIrId(vm.irRemoteId - 1) }) { Icon(Icons.Rounded.Remove, "−", tint = Palette.text) }
                Text("${vm.irRemoteId}", color = Palette.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(64.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                IconButton(onClick = { vm.updateIrId(vm.irRemoteId + 1) }) { Icon(Icons.Rounded.Add, "+", tint = Palette.text) }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { vm.updateIrId(Random.nextInt(1, 255)) }) { Icon(Icons.Rounded.Casino, "Zufällig", tint = Palette.accentA) }
            }
            ToggleRow("Aluminium-Fernbedienung", "Aus = Codes der alten weißen Apple Remote", vm.irAluminium) { vm.updateIrAluminium(it) }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GradientButton("Koppeln", Modifier.weight(1f), enabled = vm.irAvailable) { vm.irPair() }
                OutlinedButton(onClick = { vm.irUnpair() }, enabled = vm.irAvailable, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) {
                    Text("Entkoppeln", color = if (vm.irAvailable) Palette.text else Palette.textDim)
                }
            }
            Hint(
                "Halte das Handy direkt auf das Apple TV und tippe auf „Koppeln“ – das entspricht „Menü + Rechts“ gedrückt halten. " +
                    "Neuere Apple TVs (HD/4K): Einstellungen › Fernbedienungen und Geräte › Fernbedienung lernen – dort einfach die Tasten in dieser App drücken."
            )
            Hint("Lautstärke, TV/Home und Ruhezustand gehen nur im WLAN-Modus.")
        }

        Section("Allgemein") {
            ToggleRow("Haptisches Feedback", "Vibration bei Tastendruck", vm.haptics) { vm.updateHaptics(it) }
        }

        Text(
            "TV Remote 1.1 · Nicht mit Apple verbunden.",
            color = Palette.textDim, fontSize = 12.sp, modifier = Modifier.padding(vertical = 24.dp).align(Alignment.CenterHorizontally)
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title.uppercase(), color = Palette.textDim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp,
        modifier = Modifier.padding(top = 26.dp, bottom = 10.dp, start = 4.dp))
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp)).padding(16.dp), content = content)
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Palette.textDim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.text, fontSize = 15.sp)
            Text(subtitle, color = Palette.textDim, fontSize = 12.sp)
        }
        Switch(
            checked, onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Palette.accentA, checkedThumbColor = Color.White,
                uncheckedTrackColor = Palette.surface, uncheckedThumbColor = Palette.textDim, uncheckedBorderColor = Palette.stroke
            )
        )
    }
}
