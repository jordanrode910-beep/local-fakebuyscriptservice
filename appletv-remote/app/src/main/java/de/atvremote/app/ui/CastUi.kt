package de.atvremote.app.ui

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.atvremote.app.RemoteViewModel
import de.atvremote.app.cast.CastController
import de.atvremote.app.cast.CastKind
import de.atvremote.app.cast.CastState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastSheet(vm: RemoteViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var linkMode by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { vm.castPhoto(uri); onDismiss() }
    }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { vm.castVideo(uri); onDismiss() }
    }
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val d = vm.current
        if (res.resultCode == Activity.RESULT_OK && res.data != null && d != null) {
            CastController.startScreenShare(context, d, res.resultCode, res.data!!)
            onDismiss()
        }
    }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        capture.launch(mpm.createScreenCaptureIntent())
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = Color(0xFF12151D),
        contentColor = Palette.text,
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.stroke)) },
    ) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 20.dp)) {
            Text("Auf Apple TV zeigen", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                vm.current?.let { "Ziel: ${it.name} · per AirPlay" } ?: "Wähle zuerst oben ein Apple TV aus",
                color = Palette.textDim, fontSize = 13.sp
            )
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CastTile(Icons.Rounded.Image, "Foto", "aus der Galerie", Modifier.weight(1f)) {
                    pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                CastTile(Icons.Rounded.Movie, "Video", "aus der Galerie", Modifier.weight(1f)) {
                    pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CastTile(Icons.Rounded.Link, "Link", "YouTube & Videos", Modifier.weight(1f)) {
                    if (link.isBlank()) link = clipboardText(context) ?: ""
                    linkMode = !linkMode
                }
                CastTile(Icons.Rounded.ScreenShare, "Bildschirm", "Handy spiegeln", Modifier.weight(1f)) {
                    if (vm.current == null) { vm.message = "Bitte zuerst ein Apple TV auswählen"; return@CastTile }
                    if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else {
                        val mpm = context.getSystemService(MediaProjectionManager::class.java)
                        capture.launch(mpm.createScreenCaptureIntent())
                    }
                }
            }
            AnimatedVisibility(linkMode, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(Modifier.padding(top = 16.dp)) {
                    OutlinedTextField(
                        link, { link = it }, label = { Text("Link (YouTube, .mp4, .m3u8 …)") },
                        singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                    )
                    Spacer(Modifier.height(10.dp))
                    GradientButton("Auf dem Apple TV öffnen", enabled = link.isNotBlank()) {
                        vm.castLink(link); onDismiss()
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "Tipp: Du kannst auch in Galerie, Browser oder YouTube auf „Teilen“ › „TV Remote“ tippen.",
                color = Palette.textDim, fontSize = 12.sp, lineHeight = 17.sp
            )
        }
    }
}

private fun clipboardText(context: Context): String? = try {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm.primaryClip?.getItemAt(0)?.text?.toString()?.takeIf { it.contains("http") }
} catch (_: Exception) { null }

@Composable
private fun CastTile(icon: ImageVector, title: String, subtitle: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .glass(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Palette.accent), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White)
        }
        Spacer(Modifier.height(12.dp))
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Palette.text)
        Text(subtitle, color = Palette.textDim, fontSize = 12.sp)
    }
}

/** Shows what is currently being shown on the TV, with pause / stop. */
@Composable
fun CastBar(modifier: Modifier = Modifier) {
    val st = CastController.state
    AnimatedVisibility(st !is CastState.Idle && st !is CastState.NeedPin, modifier = modifier,
        enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val failed = st as? CastState.Failed
        Column(
            Modifier
                .padding(top = 12.dp)
                .fillMaxWidth()
                .glass(RoundedCornerShape(18.dp), highlighted = true)
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val kind = (st as? CastState.Playing)?.kind ?: (st as? CastState.Preparing)?.kind
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(Palette.accent), contentAlignment = Alignment.Center) {
                    if (st is CastState.Preparing) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    else Icon(
                        when (kind) {
                            CastKind.PHOTO -> Icons.Rounded.Image
                            CastKind.SCREEN -> Icons.Rounded.ScreenShare
                            CastKind.LINK -> Icons.Rounded.Link
                            else -> Icons.Rounded.Movie
                        }, null, tint = Color.White, modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when (st) {
                            is CastState.Playing -> st.title
                            is CastState.Preparing -> st.title
                            else -> "Abspielen fehlgeschlagen"
                        },
                        color = if (failed != null) Palette.err else Palette.text,
                        fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        when (st) {
                            is CastState.Playing -> when (st.kind) {
                                CastKind.PHOTO -> "Wird auf dem TV angezeigt"
                                CastKind.SCREEN -> "Bildschirm wird geteilt (ca. 3–6 s Verzögerung)"
                                else -> st.duration?.let { "${fmt(st.position)} / ${fmt(it)}" } ?: "Läuft auf dem TV"
                            }
                            is CastState.Preparing -> st.step
                            is CastState.Failed -> st.message
                            else -> ""
                        },
                        color = Palette.textDim, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
                if (st is CastState.Playing && (st.kind == CastKind.VIDEO || st.kind == CastKind.LINK)) {
                    IconButton(onClick = { CastController.togglePause() }) {
                        Icon(if (st.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, "Pause", tint = Palette.text)
                    }
                }
                IconButton(onClick = { if (failed != null) CastController.dismissError() else CastController.stop() }) {
                    Icon(if (failed != null) Icons.Rounded.Close else Icons.Rounded.Stop, "Beenden", tint = Palette.text)
                }
            }
            val p = st as? CastState.Playing
            val dur = p?.duration
            if (p != null && dur != null && dur > 0 && p.kind != CastKind.PHOTO) {
                LinearProgressIndicator(
                    progress = { (p.position / dur).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, end = 8.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = Palette.accentA, trackColor = Palette.surface,
                )
            }
        }
    }
}

private fun fmt(s: Double): String {
    val t = s.toInt().coerceAtLeast(0)
    return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
}
