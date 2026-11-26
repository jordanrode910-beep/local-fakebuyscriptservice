package de.atvremote.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import de.atvremote.app.ui.AirPlayPinDialog
import de.atvremote.app.ui.CastSheet
import de.atvremote.app.ui.DevicesSheet
import de.atvremote.app.ui.Palette
import de.atvremote.app.ui.PinDialog
import de.atvremote.app.ui.RemoteScreen
import de.atvremote.app.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    private val vm: RemoteViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (savedInstanceState == null) vm.handleShare(intent)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Palette.accentA, secondary = Palette.accentB,
                    background = Palette.bgBottom, surface = Color(0xFF12151D),
                    onSurface = Palette.text, onBackground = Palette.text,
                )
            ) {
                var settings by remember { mutableStateOf(false) }
                var devices by remember { mutableStateOf(false) }
                var cast by remember { mutableStateOf(false) }
                val snackbar = remember { SnackbarHostState() }

                LaunchedEffect(vm.message) {
                    vm.message?.let { snackbar.showSnackbar(it); vm.message = null }
                }
                LaunchedEffect(Unit) {
                    // first launch: show the device list straight away
                    if (vm.current == null && vm.mode == Mode.WIFI && intent?.action != android.content.Intent.ACTION_SEND) devices = true
                }
                BackHandler(enabled = settings) { settings = false }

                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(listOf(Palette.bgTop, Palette.bgBottom)))
                ) {
                    AnimatedContent(
                        targetState = settings,
                        transitionSpec = {
                            if (targetState) (slideInHorizontally { it / 3 } + fadeIn()) togetherWith fadeOut()
                            else fadeIn() togetherWith (slideOutHorizontally { it / 3 } + fadeOut())
                        },
                        label = "screen"
                    ) { s ->
                        if (s) SettingsScreen(vm) { settings = false }
                        else RemoteScreen(vm, onDevices = { devices = true }, onSettings = { settings = true }, onCast = { cast = true })
                    }
                    if (devices) DevicesSheet(vm) { devices = false }
                    if (cast) CastSheet(vm) { cast = false }
                    PinDialog(vm)
                    AirPlayPinDialog(vm.deviceName)
                    SnackbarHost(
                        snackbar,
                        Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)
                    ) { data ->
                        Snackbar(containerColor = Color(0xFF1E2330), contentColor = Palette.text) { Text(data.visuals.message) }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }

    override fun onPause() {
        super.onPause()
        vm.onPause()
    }
}
