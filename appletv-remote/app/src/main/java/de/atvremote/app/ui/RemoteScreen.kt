package de.atvremote.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.atvremote.app.ConnState
import de.atvremote.app.Mode
import de.atvremote.app.RemoteKey
import de.atvremote.app.RemoteViewModel

@Composable
fun RemoteScreen(vm: RemoteViewModel, onDevices: () -> Unit, onSettings: () -> Unit, onCast: () -> Unit) {
    val haptic = rememberHaptic(vm.haptics)
    val ir = vm.mode == Mode.IR
    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        // ---------------------------------------------------------- header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(enabled = !ir, onClick = onDevices)
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Palette.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(if (ir) Icons.Rounded.SettingsRemote else Icons.Rounded.Tv, null, tint = Color.White)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f, fill = false)) {
                    Text(
                        if (ir) "Infrarot" else vm.current?.name ?: "Kein Apple TV",
                        color = Palette.text, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val (color, text) = statusOf(vm)
                        StatusDot(color)
                        Text("  $text", color = Palette.textDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (!ir) Icon(Icons.Rounded.ExpandMore, null, tint = Palette.textDim, modifier = Modifier.padding(start = 4.dp))
            }
            IconButton(onClick = onCast, modifier = Modifier.size(48.dp).clip(CircleShape).glass(CircleShape)) {
                Icon(Icons.Rounded.Cast, "Auf TV zeigen", tint = Palette.text)
            }
            Spacer(Modifier.width(10.dp))
            IconButton(onClick = onSettings, modifier = Modifier.size(48.dp).clip(CircleShape).glass(CircleShape)) {
                Icon(Icons.Rounded.Tune, "Einstellungen", tint = Palette.text)
            }
        }

        Spacer(Modifier.height(16.dp))
        Segmented(
            listOf("WLAN" to Icons.Rounded.Wifi, "Infrarot" to Icons.Rounded.SettingsRemote),
            if (ir) 1 else 0
        ) { vm.switchMode(if (it == 1) Mode.IR else Mode.WIFI) }

        CastBar()

        // ---------------------------------------------------------- connection banner
        val st = vm.state
        AnimatedVisibility(!ir && st !is ConnState.Connected, enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth()
                    .glass(RoundedCornerShape(16.dp))
                    .clickable {
                        val d = vm.current
                        if (d == null || st is ConnState.Failed && vm.devices.none { it.key == d.key }) onDevices()
                        else vm.connect(d)
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (st is ConnState.Connecting) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Palette.accentA, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    when {
                        vm.current == null -> "Tippe hier, um dein Apple TV zu finden"
                        st is ConnState.Connecting -> "Verbinde mit ${vm.current?.name} …"
                        st is ConnState.Failed -> "${st.message} – tippen zum Wiederholen"
                        st is ConnState.AwaitingPin -> "Warte auf Code vom Apple TV"
                        else -> "Getrennt – tippen zum Verbinden"
                    },
                    color = if (st is ConnState.Failed) Palette.err else Palette.text,
                    fontSize = 14.sp,
                )
            }
        }

        if (ir && !vm.irAvailable) {
            Text(
                "Kein IR-Sender gefunden. Dieser Modus braucht ein Handy mit Infrarot (z. B. Xiaomi, Redmi, Poco, Huawei). Nutze sonst den WLAN-Modus.",
                color = Palette.warn, fontSize = 13.sp,
                modifier = Modifier.padding(top = 12.dp).fillMaxWidth().glass(RoundedCornerShape(16.dp)).padding(14.dp)
            )
        }

        // ---------------------------------------------------------- touchpad
        Touchpad(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 18.dp),
            haptic = haptic,
            onClick = { vm.click(it) },
            onHold = { k, down -> vm.press(k, down) },
        )

        // ---------------------------------------------------------- buttons
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                RemoteButton(Icons.Rounded.ChevronLeft, "Zurück", haptic = haptic) { vm.press(RemoteKey.MENU, it) }
                RemoteButton(Icons.Rounded.PlayArrow, "Play/Pause", secondIcon = Icons.Rounded.Pause, haptic = haptic) { vm.press(RemoteKey.PLAY_PAUSE, it) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                RemoteButton(Icons.Rounded.Tv, "TV / Home", enabled = !ir, haptic = haptic) { vm.press(RemoteKey.HOME, it) }
                RemoteButton(Icons.Rounded.PowerSettingsNew, "Ruhezustand", enabled = !ir, haptic = haptic) { vm.press(RemoteKey.POWER, it) }
            }
            VolumePill(Icons.Rounded.Add, Icons.Rounded.Remove, enabled = !ir, haptic = haptic, onKey = { k, d -> vm.press(k, d) })
        }
    }
}

private fun statusOf(vm: RemoteViewModel): Pair<Color, String> {
    if (vm.mode == Mode.IR) {
        return if (vm.irAvailable) Palette.ok to "IR-Sender bereit · ID ${vm.irRemoteId}"
        else Palette.err to "Kein IR-Sender"
    }
    return when (val s = vm.state) {
        ConnState.Connected -> Palette.ok to "Verbunden"
        ConnState.Connecting -> Palette.warn to "Verbinde …"
        ConnState.AwaitingPin -> Palette.warn to "Code eingeben"
        is ConnState.Failed -> Palette.err to s.message
        ConnState.Idle -> Palette.textDim to if (vm.current == null) "Tippen zum Auswählen" else "Nicht verbunden"
    }
}
