package de.atvremote.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the real screens to PNG (build/screenshots) for visual review. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class ScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun shot(name: String) {
        rule.waitForIdle()
        val global = Class.forName("android.view.WindowManagerGlobal")
        val inst = global.getMethod("getInstance").invoke(null)
        val f = global.getDeclaredField("mViews").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val views = (f.get(inst) as List<android.view.View>).filter { it.isShown }
        val base = views.first()
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        views.forEach { v ->
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            c.save(); c.translate(loc[0].toFloat(), loc[1].toFloat()); v.draw(c); c.restore()
        }
        val dir = File(System.getProperty("screenshotDir") ?: "build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val vm get() = androidx.lifecycle.ViewModelProvider(rule.activity)[RemoteViewModel::class.java]

    @Test fun screens() {
        rule.mainClock.advanceTimeBy(1500)
        rule.runOnUiThread {
            // fake a discovered device list for the picker
            vm.devices.addAll(listOf(
                AtvDevice("Wohnzimmer", "192.168.178.34", 49153, "AppleTV14,1"),
                AtvDevice("Schlafzimmer", "192.168.178.51", 49153, "AppleTV6,2"),
            ))
        }
        rule.mainClock.advanceTimeBy(600)
        shot("1_devices")

        rule.onNodeWithText("Wohnzimmer").performClick()
        rule.mainClock.advanceTimeBy(1500)
        shot("2_remote")

        rule.runOnUiThread {
            de.atvremote.app.cast.CastController.debugSetState(
                de.atvremote.app.cast.CastState.Playing("Urlaub_Kroatien.mp4", de.atvremote.app.cast.CastKind.VIDEO, 83.0, 245.0)
            )
        }
        rule.mainClock.advanceTimeBy(800)
        shot("6_casting")
        rule.runOnUiThread { de.atvremote.app.cast.CastController.debugSetState(de.atvremote.app.cast.CastState.Idle) }
        rule.mainClock.advanceTimeBy(800)

        rule.onNodeWithText("Infrarot", substring = true).performClick()
        rule.mainClock.advanceTimeBy(600)
        shot("3_remote_ir")

        rule.onNodeWithContentDescription("Einstellungen").performClick()
        rule.mainClock.advanceTimeBy(1000)
        shot("4_settings")

        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("  WLAN").performClick()
        rule.mainClock.advanceTimeBy(600)
        // show the code dialog as it appears while pairing
        rule.runOnUiThread {
            val f = RemoteViewModel::class.java.getDeclaredField("state\$delegate").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (f.get(vm) as androidx.compose.runtime.MutableState<ConnState>).value = ConnState.AwaitingPin
        }
        rule.mainClock.advanceTimeBy(800)
        shot("5_pin")

        rule.runOnUiThread {
            val f = RemoteViewModel::class.java.getDeclaredField("state\$delegate").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (f.get(vm) as androidx.compose.runtime.MutableState<ConnState>).value = ConnState.Connected
        }
        rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithContentDescription("Auf TV zeigen").performClick()
        rule.mainClock.advanceTimeBy(1200)
        shot("7_cast_menu")
    }
}
