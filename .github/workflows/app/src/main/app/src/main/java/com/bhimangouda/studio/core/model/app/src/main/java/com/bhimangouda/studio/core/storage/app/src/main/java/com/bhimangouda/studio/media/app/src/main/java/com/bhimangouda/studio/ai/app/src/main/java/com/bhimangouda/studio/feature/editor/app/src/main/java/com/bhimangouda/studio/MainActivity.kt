package com.bhimangouda.studio

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import com.bhimangouda.studio.ai.VoiceoverRecorder
import com.bhimangouda.studio.core.model.*
import com.bhimangouda.studio.feature.editor.EditorViewModel
import com.bhimangouda.studio.media.ExportProgressState
import com.bhimangouda.studio.media.ExportResolution
import com.bhimangouda.studio.media.HardwareCapabilityProber
import kotlinx.coroutines.delay
import java.io.File

object StudioColors {
    val VoidBlack = Color(0xFF04060A)
    val DeepObsidian = Color(0xFF0B101B)
    val PanelSurface = Color(0xFF121A2A)
    val BorderGlow = Color(0xFF243452)
    val ElectricBlue = Color(0xFF00E5FF)
    val CyberPurple = Color(0xFF8B5CF6)
    val NeonMint = Color(0xFF00FFA3)
    val NeonMagenta = Color(0xFFFF2E93)
    val TextPrimary = Color(0xFFF3F7FF)
    val TextSecondary = Color(0xFF94A3B8)
    val NeonGradient = Brush.linearGradient(listOf(ElectricBlue, CyberPurple))
}

@UnstableApi
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = StudioColors.ElectricBlue,
                    secondary = StudioColors.CyberPurple,
                    background = StudioColors.VoidBlack,
                    surface = StudioColors.DeepObsidian,
                    onBackground = StudioColors.TextPrimary,
                    onSurface = StudioColors.TextPrimary
                )
            ) {
                BhimangoudaAppRoot()
            }
        }
    }
}

private enum class AppScreen { DASHBOARD, EDITOR }
private enum class EditorTab { MEDIA, EDIT, COLOR, FX, TEXT, AUDIO, PRO }

@UnstableApi
@Composable
fun BhimangoudaAppRoot(vm: EditorViewModel = viewModel()) {
    var screen by remember { mutableStateOf(AppScreen.DASHBOARD) }
    var showExportSheet by remember { mutableStateOf(false) }
    var infoDialogTitle by remember { mutableStateOf<String?>(null) }
    var infoDialogBody by remember { mutableStateOf("") }

    val context = LocalContext.current
    val projects by vm.projects.collectAsState()
    val exports by vm.exports.collectAsState()
    val statusMsg by vm.statusMessage.collectAsState()

    val autoCutPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            vm.runAutoCutOnVideo(uri)
            screen = AppScreen.EDITOR
        }
    }

    Box(Modifier.fillMaxSize().background(StudioColors.VoidBlack)) {
        if (screen == AppScreen.DASHBOARD) {
            HomeDashboard(
                projects = projects,
                exports = exports,
                onNewProject = { vm.createNewProject(); screen = AppScreen.EDITOR },
                onAutoCut = { autoCutPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                onTemplates = {
                    infoDialogTitle = "Smart Video Templates"
                    infoDialogBody = "Select a project inside the Editor and apply Cinematic, Glitch, VHS, or Light Leak presets directly on your timeline."
                    vm.createNewProject("Template_Reel", FxFilterType.CINEMATIC)
                    screen = AppScreen.EDITOR
                },
                onAiTools = {
                    infoDialogTitle = "On-Device AI Engine"
                    infoDialogBody = "• AutoCut Scene Detection: Active (runs offline via frame difference analysis)\n• Audio Beat Sync: Active (PCM energy onset detector)\n• Auto-Captions & Background Removal: Require optional downloadable TFLite/Whisper model packs."
                },
                onTutorials = {
                    infoDialogTitle = "BHIMANGOUDA STUDIO Quick Guide"
                    infoDialogBody = "1. Tap New Project → Import Video/Images/Music.\n2. Large videos automatically build lightweight 540p proxies for smooth 4GB RAM editing.\n3. Use Split, Color, FX, Text, Chroma Key & Export MP4 straight to Gallery."
                },
                onOpenProject = { vm.openProject(it); screen = AppScreen.EDITOR },
                onWatchExport = { uriStr ->
                    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uriStr), "video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    runCatching { context.startActivity(intent) }
                }
            )
        } else {
            EditorScreen(
                vm = vm,
                onBack = { screen = AppScreen.DASHBOARD },
                onOpenExport = { showExportSheet = true }
            )
        }

        if (showExportSheet) {
            ExportDialog(vm = vm, onDismiss = { showExportSheet = false; vm.clearExportState() })
        }

        if (infoDialogTitle != null) {
            AlertDialog(
                onDismissRequest = { infoDialogTitle = null },
                title = { Text(infoDialogTitle ?: "") },
                text = { Text(infoDialogBody) },
                confirmButton = { Button(onClick = { infoDialogTitle = null }) { Text("Got it") } }
            )
        }

        statusMsg?.let { msg ->
            Snackbar(
                modifier = Modifier.align(Alignment.TopCenter).padding(16.dp),
                action = { TextButton(onClick = { vm.clearMessage() }) { Text("OK") } }
            ) { Text(msg) }
        }
    }
}

@Composable
private fun HomeDashboard(
    projects: List<StudioProject>,
    exports: List<Pair<String, String>>,
    onNewProject: () -> Unit,
    onAutoCut: () -> Unit,
    onTemplates: () -> Unit,
    onAiTools: () -> Unit,
    onTutorials: () -> Unit,
    onOpenProject: (StudioProject) -> Unit,
    onWatchExport: (String) -> Unit
) {
    val drafts = projects.filter { it.isDraft }
    val recent = projects.take(6)

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        contentPadding = PaddingValues(top = 20.dp, bottom = 32.dp)
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("BHIMANGOUDA STUDIO", fontSize = 20.sp, fontWeight = FontWeight.Black, color = StudioColors.TextPrimary)
                    Text("BHIMANGOUDA_18 • 4GB RAM OPTIMIZED", fontSize = 11.sp, color = StudioColors.ElectricBlue)
                }
                IconButton(onClick = onTutorials) {
                    Icon(Icons.Rounded.HelpOutline, contentDescription = "Tutorials", tint = StudioColors.ElectricBlue)
                }
            }
        }

        if (drafts.isNotEmpty()) {
            item {
                val topDraft = drafts.first()
                Card(
                    colors = CardDefaults.cardColors(containerColor = StudioColors.PanelSurface),
                    modifier = Modifier.border(1.dp, StudioColors.ElectricBlue, RoundedCornerShape(14.dp))
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Restore, contentDescription = null, tint = StudioColors.ElectricBlue)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Unfinished Draft", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(topDraft.name, fontSize = 12.sp, color = StudioColors.TextSecondary)
                        }
                        Button(onClick = { onOpenProject(topDraft) }) { Text("Resume") }
                    }
                }
            }
        }

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(StudioColors.NeonGradient)
                    .clickable(onClick = onNewProject)
                    .padding(18.dp)
            ) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("New Project", fontSize = 22.sp, fontWeight = FontWeight.Black, color = Color.Black)
                        Text("Multi-Track • GPU Grading • Export MP4", fontSize = 12.sp, color = Color.Black.copy(alpha = 0.8f))
                    }
                    Surface(shape = RoundedCornerShape(14.dp), color = Color.Black) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = StudioColors.ElectricBlue, modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuickTile("AutoCut", Icons.Rounded.AutoFixHigh, StudioColors.ElectricBlue, Modifier.weight(1f), onAutoCut)
                QuickTile("Templates", Icons.Rounded.ViewCarousel, StudioColors.CyberPurple, Modifier.weight(1f), onTemplates)
                QuickTile("AI Tools", Icons.Rounded.Psychology, StudioColors.NeonMint, Modifier.weight(1f), onAiTools)
                QuickTile("Tutorials", Icons.Rounded.PlayLesson, StudioColors.NeonMagenta, Modifier.weight(1f), onTutorials)
            }
        }

        item {
            Text("Recent Projects (${recent.size})", fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)
            Spacer(Modifier.height(8.dp))
            if (recent.isEmpty()) {
                Text("No saved projects yet.", color = StudioColors.TextSecondary, fontSize = 13.sp)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(recent, key = { it.id }) { p ->
                        Column(
                            Modifier.width(150.dp).clip(RoundedCornerShape(14.dp)).background(StudioColors.PanelSurface)
                                .border(1.dp, StudioColors.BorderGlow, RoundedCornerShape(14.dp))
                                .clickable { onOpenProject(p) }.padding(12.dp)
                        ) {
                            Text(p.name, fontWeight = FontWeight.Bold, maxLines = 1, fontSize = 13.sp)
                            Text("${p.totalDurationMs / 1000}s • ${if (p.isDraft) "Draft" else "Done"}", fontSize = 11.sp, color = StudioColors.TextSecondary)
                        }
                    }
                }
            }
        }

        item {
            Text("Exported Videos (${exports.size})", fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)
            Spacer(Modifier.height(8.dp))
            if (exports.isEmpty()) {
                Text("Exported MP4s will appear here.", color = StudioColors.TextSecondary, fontSize = 13.sp)
            } else {
                exports.forEach { (uri, title) ->
                    ListItem(
                        headlineContent = { Text(title, fontSize = 14.sp) },
                        supportingContent = { Text("Movies/BhimangoudaStudio", fontSize = 11.sp) },
                        leadingContent = { Icon(Icons.Rounded.Movie, contentDescription = null, tint = StudioColors.ElectricBlue) },
                        modifier = Modifier.padding(bottom = 6.dp).clip(RoundedCornerShape(12.dp))
                            .background(StudioColors.PanelSurface).clickable { onWatchExport(uri) }
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickTile(label: String, icon: ImageVector, tint: Color, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(StudioColors.PanelSurface)
            .border(1.dp, StudioColors.BorderGlow, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, fontSize = 11.sp, color = StudioColors.TextPrimary)
    }
}

@UnstableApi
@Composable
private fun EditorScreen(
    vm: EditorViewModel,
    onBack: () -> Unit,
    onOpenExport: () -> Unit
) {
    val context = LocalContext.current
    val project by vm.project.collectAsState()
    val playheadMs by vm.playheadMs.collectAsState()
    val selectedId by vm.selectedClipId.collectAsState()
    val zoom by vm.zoomPxPerSec.collectAsState()
    val compVersion by vm.compositionVersion.collectAsState()

    var activeTab by remember { mutableStateOf(EditorTab.MEDIA) }
    var isPlaying by remember { mutableStateOf(false) }

    val player = remember { CompositionPlayer.Builder(context).build() }
    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release() }
    }

    LaunchedEffect(compVersion) {
        val hasClips = project.tracks.any { it.clips.isNotEmpty() }
        if (hasClips) {
            player.setComposition(vm.buildPreviewComposition())
            player.prepare()
        }
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            vm.setPlayhead(player.currentPosition)
            delay(60L)
        }
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEachIndexed { idx, uri -> vm.importMediaUri(uri, TrackType.VIDEO, "Video_${idx + 1}") }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEachIndexed { idx, uri -> vm.importMediaUri(uri, TrackType.IMAGE, "Photo_${idx + 1}") }
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.importMediaUri(uri, TrackType.AUDIO, "Music")
    }

    val voiceRecorder = remember { VoiceoverRecorder(context) }
    var isRecordingVo by remember { mutableStateOf(false) }
    var lastRecordedFile by remember { mutableStateOf<File?>(null) }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            lastRecordedFile = voiceRecorder.startRecording()
            isRecordingVo = lastRecordedFile != null
        }
    }

    val selectedClip = project.tracks.flatMap { it.clips }.firstOrNull { it.id == selectedId }

    Column(Modifier.fillMaxSize().background(StudioColors.VoidBlack)) {
        // Top Toolbar
        Row(
            Modifier.fillMaxWidth().background(StudioColors.DeepObsidian).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { player.pause(); onBack() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Text(project.name, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1)
            IconButton(onClick = { vm.undo() }, enabled = vm.canUndo) {
                Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
            }
            IconButton(onClick = { vm.redo() }, enabled = vm.canRedo) {
                Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
            }
            Button(
                onClick = { player.pause(); onOpenExport() },
                colors = ButtonDefaults.buttonColors(containerColor = StudioColors.ElectricBlue, contentColor = Color.Black),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) { Text("Export", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
        }

        // Video Preview Viewport
        Box(
            Modifier.fillMaxWidth().weight(0.42f).background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (project.tracks.all { it.clips.isEmpty() }) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.VideoLibrary, contentDescription = null, tint = StudioColors.ElectricBlue, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("Import a video or image below to start editing", color = StudioColors.TextSecondary, fontSize = 13.sp)
                }
            } else {
                ContentFrame(
                    player = player,
                    surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Transport Controls + Frame-by-Frame
        Row(
            Modifier.fillMaxWidth().background(StudioColors.PanelSurface).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("${playheadMs / 1000.0}s / ${project.totalDurationMs / 1000.0}s", fontSize = 12.sp, color = StudioColors.ElectricBlue)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.stepFrame(player, -1) }) { Icon(Icons.Rounded.SkipPrevious, contentDescription = "-1 Frame") }
                IconButton(onClick = { if (player.isPlaying) player.pause() else player.play() }) {
                    Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = "Play/Pause", tint = StudioColors.ElectricBlue)
                }
                IconButton(onClick = { vm.stepFrame(player, 1) }) { Icon(Icons.Rounded.SkipNext, contentDescription = "+1 Frame") }
            }
            Row {
                IconButton(onClick = { vm.setZoom(zoom - 20f) }) { Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom Out") }
                IconButton(onClick = { vm.setZoom(zoom + 20f) }) { Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom In") }
            }
        }

        // Multi-Track Timeline
        val scrollState = rememberScrollState()
        val density = LocalDensity.current
        Box(Modifier.fillMaxWidth().height(190.dp).background(StudioColors.DeepObsidian)) {
            Row(
                Modifier.fillMaxSize().horizontalScroll(scrollState).pointerInput(zoom) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        val nextMs = (playheadMs - ((drag.x / zoom) * 1000f).toLong()).coerceAtLeast(0L)
                        vm.setPlayhead(nextMs)
                        player.seekTo(nextMs)
                    }
                }
            ) {
                Spacer(Modifier.width(120.dp))
                Column(Modifier.widthIn(min = 800.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    project.tracks.forEach { track ->
                        val bg = when (track.type) {
                            TrackType.VIDEO -> Color(0xFF1D3B60)
                            TrackType.OVERLAY -> Color(0xFF3E2661)
                            TrackType.IMAGE -> Color(0xFF194B4E)
                            TrackType.TEXT -> Color(0xFF562349)
                            TrackType.AUDIO -> Color(0xFF174D35)
                        }
                        Box(Modifier.fillMaxWidth().height(30.dp).background(StudioColors.VoidBlack.copy(alpha = 0.5f), RoundedCornerShape(6.dp))) {
                            track.clips.forEach { c ->
                                val wDp = with(density) { ((c.effectiveDurationMs / 1000f) * zoom).toDp().coerceAtLeast(36.dp) }
                                val xDp = with(density) { ((c.timelineStartMs / 1000f) * zoom).toDp() }
                                Box(
                                    Modifier.offset(x = xDp).width(wDp).fillMaxHeight()
                                        .clip(RoundedCornerShape(6.dp)).background(bg)
                                        .border(if (c.id == selectedId) 2.dp else 1.dp, if (c.id == selectedId) StudioColors.ElectricBlue else StudioColors.BorderGlow, RoundedCornerShape(6.dp))
                                        .clickable { vm.selectClip(c.id) }.padding(horizontal = 6.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Text(c.displayName, fontSize = 10.sp, maxLines = 1, color = StudioColors.TextPrimary)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.width(200.dp))
            }
            Box(Modifier.align(Alignment.CenterStart).offset(x = 120.dp).width(2.dp).fillMaxHeight().background(StudioColors.ElectricBlue))
        }

        // Contextual Tool Controls Panel
        Box(Modifier.fillMaxWidth().weight(0.32f).background(StudioColors.PanelSurface).padding(10.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (activeTab) {
                    EditorTab.MEDIA -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }, Modifier.weight(1f)) { Text("+ Video") }
                            Button(onClick = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.weight(1f)) { Text("+ Image") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { audioPicker.launch("audio/*") }, Modifier.weight(1f)) { Text("+ Music") }
                            OutlinedButton(
                                onClick = {
                                    if (!isRecordingVo) micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    else {
                                        val res = voiceRecorder.stopRecording()
                                        isRecordingVo = false
                                        if (res != null) {
                                            vm.importMediaUri(Uri.fromFile(res.first), TrackType.AUDIO, "Voiceover")
                                        }
                                    }
                                },
                                Modifier.weight(1f)
                            ) { Text(if (isRecordingVo) "Stop VO" else "Record VO") }
                        }
                    }
                    EditorTab.EDIT -> {
                        if (selectedClip == null) Text("Tap a clip on the timeline to edit it.", color = StudioColors.TextSecondary)
                        else {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { vm.splitSelectedAtPlayhead() }) { Text("Split") }
                                OutlinedButton(onClick = { vm.rotateSelected90() }) { Text("Rotate 90°") }
                                OutlinedButton(onClick = { vm.duplicateSelected() }) { Text("Duplicate") }
                                OutlinedButton(onClick = { vm.deleteSelected() }) { Text("Delete") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { vm.trimSelectedBy(500L, 0L) }) { Text("Trim Start +0.5s") }
                                OutlinedButton(onClick = { vm.trimSelectedBy(0L, -500L) }) { Text("Trim End -0.5s") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(0.5f, 1f, 1.5f, 2f).forEach { spd ->
                                    FilterChip(selected = false, onClick = { vm.setSpeedSelected(spd) }, label = { Text("${spd}x") })
                                }
                            }
                        }
                    }
                    EditorTab.COLOR -> {
                        if (selectedClip == null) Text("Select a video/image clip for color grading.", color = StudioColors.TextSecondary)
                        else {
                            val cg = selectedClip.colorGrade
                            ColorSlider("Brightness", cg.brightness, -0.5f..0.5f) { vm.updateLiveColor(selectedClip.id, cg.copy(brightness = it)) }
                            ColorSlider("Contrast", cg.contrast, 0.5f..2f) { vm.updateLiveColor(selectedClip.id, cg.copy(contrast = it)) }
                            ColorSlider("Saturation", cg.saturation, 0f..2f) { vm.updateLiveColor(selectedClip.id, cg.copy(saturation = it)) }
                            ColorSlider("Temperature", cg.temperature, -1f..1f) { vm.updateLiveColor(selectedClip.id, cg.copy(temperature = it)) }
                            ColorSlider("Tint", cg.tint, -1f..1f) { vm.updateLiveColor(selectedClip.id, cg.copy(tint = it)) }
                            ColorSlider("Highlights", cg.highlights, -1f..1f) { vm.updateLiveColor(selectedClip.id, cg.copy(highlights = it)) }
                            ColorSlider("Shadows", cg.shadows, -1f..1f) { vm.updateLiveColor(selectedClip.id, cg.copy(shadows = it)) }
                            ColorSlider("Sharpen", cg.sharpen, 0f..1f) { vm.updateLiveColor(selectedClip.id, cg.copy(sharpen = it)) }
                            ColorSlider("Fade", cg.fade, 0f..0.5f) { vm.updateLiveColor(selectedClip.id, cg.copy(fade = it)) }
                            ColorSlider("Vignette", cg.vignette, 0f..1f) { vm.updateLiveColor(selectedClip.id, cg.copy(vignette = it)) }
                            TextButton(onClick = { vm.updateLiveColor(selectedClip.id, ColorGradeParams()) }) { Text("Reset Color") }
                        }
                    }
                    EditorTab.FX -> {
                        if (selectedClip == null) Text("Select a clip to apply GPU FX.", color = StudioColors.TextSecondary)
                        else {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(FxFilterType.entries) { fx ->
                                    FilterChip(
                                        selected = selectedClip.fxFilter == fx,
                                        onClick = { vm.updateFx(selectedClip.id, fx, selectedClip.fxIntensity) },
                                        label = { Text(fx.name) }
                                    )
                                }
                            }
                            ColorSlider("FX Intensity", selectedClip.fxIntensity, 0f..1f) {
                                vm.updateFx(selectedClip.id, selectedClip.fxFilter, it)
                            }
                        }
                    }
                    EditorTab.TEXT -> {
                        var draftTxt by remember { mutableStateOf("BHIMANGOUDA STUDIO") }
                        OutlinedTextField(value = draftTxt, onValueChange = { draftTxt = it }, label = { Text("Caption / Text") }, modifier = Modifier.fillMaxWidth())
                        Button(onClick = { vm.addTextClip(draftTxt, 0xFF00E5FF, 28f) }) { Text("Add Text at Playhead") }
                    }
                    EditorTab.AUDIO -> {
                        if (selectedClip == null) Text("Select an audio or video clip.", color = StudioColors.TextSecondary)
                        else {
                            var vol by remember(selectedClip.id) { mutableFloatStateOf(selectedClip.volume) }
                            ColorSlider("Volume", vol, 0f..2f) { vol = it }
                            Button(onClick = { vm.updateAudioParams(selectedClip.id, vol, 400L, 400L) }) { Text("Apply Volume + 0.4s Fades") }
                        }
                        if (lastRecordedFile != null) {
                            OutlinedButton(onClick = { vm.detectBeatsOnVoiceoverFile(lastRecordedFile!!) }) { Text("Detect Beat Markers") }
                        }
                    }
                    EditorTab.PRO -> {
                        if (selectedClip == null) Text("Select a clip for Chroma Key, Mask & Keyframes.", color = StudioColors.TextSecondary)
                        else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = selectedClip.chromaKey.enabled,
                                    onCheckedChange = { vm.updateChroma(selectedClip.id, selectedClip.chromaKey.copy(enabled = it)) }
                                )
                                Text("Green-Screen Chroma Key")
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                MaskShape.entries.forEach { shape ->
                                    FilterChip(
                                        selected = selectedClip.mask.shape == shape,
                                        onClick = { vm.updateMask(selectedClip.id, selectedClip.mask.copy(shape = shape)) },
                                        label = { Text("Mask: ${shape.name}") }
                                    )
                                }
                            }
                            Button(onClick = { vm.addKeyframeAtPlayhead(selectedClip.id) }) { Text("+ Add Keyframe at Playhead") }
                        }
                    }
                }
            }
        }

        // Bottom Feature Tabs
        Row(
            Modifier.fillMaxWidth().background(StudioColors.VoidBlack).horizontalScroll(rememberScrollState()).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            EditorTab.entries.forEach { tab ->
                FilterChip(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    label = { Text(tab.name, fontSize = 11.sp) }
                )
            }
        }
    }
}

@Composable
private fun ColorSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 11.sp, color = StudioColors.TextSecondary)
            Text(String.format("%.2f", value), fontSize = 11.sp, color = StudioColors.ElectricBlue)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@UnstableApi
@Composable
private fun ExportDialog(vm: EditorViewModel, onDismiss: () -> Unit) {
    val caps = remember { HardwareCapabilityProber.probe() }
    var selectedRes by remember { mutableStateOf(caps.supportedResolutions.firstOrNull() ?: ExportResolution.HD_720P) }
    var selectedFps by remember { mutableStateOf(caps.supportedFps.firstOrNull() ?: 30) }
    val exportState by vm.exportState.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export Studio (MP4)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Resolution (Hardware Checked):", fontSize = 12.sp, color = StudioColors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    caps.supportedResolutions.forEach { res ->
                        FilterChip(selected = selectedRes == res, onClick = { selectedRes = res }, label = { Text(res.label.substringBefore(" ")) })
                    }
                }
                Text("Frame Rate:", fontSize = 12.sp, color = StudioColors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    caps.supportedFps.forEach { fps ->
                        FilterChip(selected = selectedFps == fps, onClick = { selectedFps = fps }, label = { Text("${fps}fps") })
                    }
                }

                when (val st = exportState) {
                    is ExportProgressState.Running -> {
                        LinearProgressIndicator(progress = { st.percent / 100f }, modifier = Modifier.fillMaxWidth())
                        Text("Rendering MP4... ${st.percent}%", color = StudioColors.ElectricBlue)
                    }
                    is ExportProgressState.Completed -> {
                        Text("Saved to Gallery! (${String.format("%.1f", st.fileSizeMb)} MB)", color = StudioColors.NeonMint)
                    }
                    is ExportProgressState.Failed -> {
                        Text("Export Failed: ${st.reason}", color = Color.Red, fontSize = 12.sp)
                    }
                    null -> Unit
                }
            }
        },
        confirmButton = {
            if (exportState !is ExportProgressState.Running) {
                Button(onClick = { vm.startExport(selectedRes, selectedFps) }) { Text("Start Export") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
