package de.atvremote.app.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.atvremote.app.RemoteKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

object Palette {
    val bgTop = Color(0xFF141927)
    val bgBottom = Color(0xFF07080C)
    val surface = Color(0x14FFFFFF)
    val surfaceHi = Color(0x1FFFFFFF)
    val stroke = Color(0x1AFFFFFF)
    val text = Color(0xFFF2F4F8)
    val textDim = Color(0xFF8B93A7)
    val accentA = Color(0xFF6E8BFF)
    val accentB = Color(0xFFB06BFF)
    val ok = Color(0xFF34D399)
    val warn = Color(0xFFFBBF24)
    val err = Color(0xFFF87171)
    val accent = Brush.linearGradient(listOf(accentA, accentB))
}

@Composable
fun rememberHaptic(enabled: Boolean): (Boolean) -> Unit {
    val view = LocalView.current
    return remember(enabled, view) {
        { strong: Boolean ->
            if (enabled) view.performHapticFeedback(
                if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
            )
        }
    }
}

fun Modifier.glass(shape: Shape, highlighted: Boolean = false) = this
    .clip(shape)
    .background(
        Brush.verticalGradient(
            if (highlighted) listOf(Color(0x2EFFFFFF), Color(0x14FFFFFF))
            else listOf(Color(0x1CFFFFFF), Color(0x0AFFFFFF))
        )
    )
    .border(1.dp, Palette.stroke, shape)

/** Press-and-hold aware button: reports down on touch and up on release. */
@Composable
fun RemoteButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 72.dp,
    shape: Shape = CircleShape,
    enabled: Boolean = true,
    secondIcon: ImageVector? = null,
    haptic: (Boolean) -> Unit,
    onPress: (Boolean) -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "s")
    Box(
        modifier
            .size(size)
            .scale(scale)
            .glass(shape, pressed)
            .pointerInput(enabled) {
                detectTapGestures(onPress = {
                    if (!enabled) { onPress(true); onPress(false); return@detectTapGestures }
                    pressed = true
                    haptic(false)
                    onPress(true)
                    tryAwaitRelease()
                    pressed = false
                    onPress(false)
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (enabled) Palette.text else Palette.textDim.copy(alpha = 0.35f)
        if (secondIcon == null) Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(28.dp))
        else Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
            Icon(secondIcon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
fun VolumePill(
    up: ImageVector,
    down: ImageVector,
    enabled: Boolean,
    haptic: (Boolean) -> Unit,
    onKey: (RemoteKey, Boolean) -> Unit,
    width: Dp = 72.dp,
    height: Dp = 160.dp,
) {
    val shape = RoundedCornerShape(width / 2)
    Column(
        Modifier
            .width(width)
            .height(height)
            .glass(shape),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PillHalf(up, "Lauter", enabled, haptic) { onKey(RemoteKey.VOL_UP, it) }
        Box(Modifier.width(24.dp).height(1.dp).background(Palette.stroke))
        PillHalf(down, "Leiser", enabled, haptic) { onKey(RemoteKey.VOL_DOWN, it) }
    }
}

@Composable
private fun PillHalf(icon: ImageVector, label: String, enabled: Boolean, haptic: (Boolean) -> Unit, onPress: (Boolean) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.85f else 1f, label = "p")
    Box(
        Modifier
            .size(72.dp, 78.dp)
            .pointerInput(enabled) {
                detectTapGestures(onPress = {
                    if (!enabled) { onPress(true); onPress(false); return@detectTapGestures }
                    pressed = true; haptic(false); onPress(true)
                    tryAwaitRelease()
                    pressed = false; onPress(false)
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, label, tint = if (enabled) Palette.text else Palette.textDim.copy(alpha = 0.35f), modifier = Modifier.size(28.dp).scale(scale))
    }
}

/**
 * Siri-Remote-style touch surface: swipe = direction, tap centre = select,
 * tap edge = direction, long press = hold.
 */
@Composable
fun Touchpad(
    modifier: Modifier,
    haptic: (Boolean) -> Unit,
    onClick: (RemoteKey) -> Unit,
    onHold: (RemoteKey, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var touch by remember { mutableStateOf<Offset?>(null) }
    var flash by remember { mutableStateOf<RemoteKey?>(null) }
    val glow by animateFloatAsState(if (touch != null) 1f else 0f, label = "g")
    val shape = RoundedCornerShape(44.dp)

    BoxWithConstraints(modifier) {
        val side = min(maxWidth.value, maxHeight.value).dp
        Box(
            Modifier
                .size(side)
                .align(Alignment.Center)
                .glass(shape)
                .pointerInput(Unit) {
                    val threshold = 42.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val start = down.position
                        var origin = start
                        var moved = false
                        var held: RemoteKey? = null
                        touch = start
                        val w = size.width.toFloat(); val h = size.height.toFloat()
                        fun region(p: Offset): RemoteKey {
                            val dx = p.x - w / 2; val dy = p.y - h / 2
                            val r = min(w, h)
                            return when {
                                dx * dx + dy * dy < (r * 0.26f) * (r * 0.26f) -> RemoteKey.SELECT
                                abs(dx) > abs(dy) -> if (dx > 0) RemoteKey.RIGHT else RemoteKey.LEFT
                                else -> if (dy > 0) RemoteKey.DOWN else RemoteKey.UP
                            }
                        }
                        val holdJob: Job = scope.launch {
                            delay(480)
                            if (!moved) {
                                val k = region(start)
                                held = k; flash = k
                                haptic(true)
                                onHold(k, true)
                            }
                        }
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            touch = ch.position
                            val d = ch.position - origin
                            if (held == null && d.getDistance() > threshold) {
                                moved = true
                                holdJob.cancel()
                                val key = if (abs(d.x) > abs(d.y)) {
                                    if (d.x > 0) RemoteKey.RIGHT else RemoteKey.LEFT
                                } else {
                                    if (d.y > 0) RemoteKey.DOWN else RemoteKey.UP
                                }
                                flash = key
                                haptic(false)
                                onClick(key)
                                origin = ch.position
                            }
                            ch.consume()
                        }
                        holdJob.cancel()
                        val h0 = held
                        if (h0 != null) onHold(h0, false)
                        else if (!moved) {
                            val k = region(start)
                            flash = k
                            haptic(false)
                            onClick(k)
                        }
                        touch = null
                        scope.launch { delay(160); flash = null }
                    }
                }
        ) {
            val accentA = Palette.accentA; val accentB = Palette.accentB
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = min(size.width, size.height)
                // centre ring
                drawCircle(
                    brush = Brush.linearGradient(listOf(accentA.copy(alpha = 0.55f), accentB.copy(alpha = 0.55f))),
                    radius = r * 0.13f, center = c, style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(Color(0x0FFFFFFF), radius = r * 0.26f, center = c)
                val t = touch
                if (t != null || glow > 0f) {
                    val p = t ?: c
                    drawCircle(
                        Brush.radialGradient(
                            listOf(accentB.copy(alpha = 0.35f * glow), accentA.copy(alpha = 0.12f * glow), Color.Transparent),
                            center = p, radius = r * 0.45f
                        ),
                        radius = r * 0.45f, center = p
                    )
                }
            }
            val arrowTint = { k: RemoteKey -> if (flash == k) Palette.text else Palette.textDim.copy(alpha = 0.55f) }
            Icon(Icons.Rounded.KeyboardArrowUp, null, tint = arrowTint(RemoteKey.UP), modifier = Modifier.align(Alignment.TopCenter).padding(top = 18.dp).size(30.dp))
            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = arrowTint(RemoteKey.DOWN), modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp).size(30.dp))
            Icon(Icons.Rounded.KeyboardArrowLeft, null, tint = arrowTint(RemoteKey.LEFT), modifier = Modifier.align(Alignment.CenterStart).padding(start = 18.dp).size(30.dp))
            Icon(Icons.Rounded.KeyboardArrowRight, null, tint = arrowTint(RemoteKey.RIGHT), modifier = Modifier.align(Alignment.CenterEnd).padding(end = 18.dp).size(30.dp))
            Text(
                "OK", color = if (flash == RemoteKey.SELECT) Palette.text else Palette.textDim.copy(alpha = 0.7f),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = 2.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
fun Segmented(options: List<Pair<String, ImageVector>>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .glass(shape)
            .padding(4.dp)
    ) {
        options.forEachIndexed { i, (label, icon) ->
            val sel = i == selected
            Row(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (sel) Palette.accent else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)))
                    .pointerInput(i) { detectTapGestures { onSelect(i) } },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, tint = if (sel) Color.White else Palette.textDim, modifier = Modifier.size(18.dp))
                Text("  $label", color = if (sel) Color.White else Palette.textDim, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }
    }
}

@Composable
fun StatusDot(color: Color) {
    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
}
