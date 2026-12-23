package com.bhimangouda.studio.feature.editor

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import com.bhimangouda.studio.ai.BeatDetector
import com.bhimangouda.studio.ai.MediaProbe
import com.bhimangouda.studio.ai.SceneDetector
import com.bhimangouda.studio.core.model.*
import com.bhimangouda.studio.core.storage.ProjectStore
import com.bhimangouda.studio.media.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@UnstableApi
class EditorViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val store = ProjectStore(appContext)
    private val compositionBuilder = CompositionBuilder()
    private val exportEngine = ExportEngine(appContext)

    private val _projects = MutableStateFlow<List<StudioProject>>(emptyList())
    val projects: StateFlow<List<StudioProject>> = _projects.asStateFlow()

    private val _exports = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val exports: StateFlow<List<Pair<String, String>>> = _exports.asStateFlow()

    private val _project = MutableStateFlow(StudioProject())
    val project: StateFlow<StudioProject> = _project.asStateFlow()

    private val _playheadMs = MutableStateFlow(0L)
    val playheadMs: StateFlow<Long> = _playheadMs.asStateFlow()

    private val _selectedClipId = MutableStateFlow<String?>(null)
    val selectedClipId: StateFlow<String?> = _selectedClipId.asStateFlow()

    private val _zoomPxPerSec = MutableStateFlow(64f)
    val zoomPxPerSec: StateFlow<Float> = _zoomPxPerSec.asStateFlow()

    private val _compositionVersion = MutableStateFlow(0)
    val compositionVersion: StateFlow<Int> = _compositionVersion.asStateFlow()

    private val _exportState = MutableStateFlow<ExportProgressState?>(null)
    val exportState: StateFlow<ExportProgressState?> = _exportState.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val undoStack = ArrayDeque<StudioProject>()
    private val redoStack = ArrayDeque<StudioProject>()
    val liveUniformMap = mutableMapOf<String, AtomicReference<ShaderUniformSnapshot>>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    init {
        refreshLibrary()
    }

    fun refreshLibrary() {
        viewModelScope.launch {
            _projects.value = store.loadAllProjects()
            _exports.value = store.loadExportRecords()
        }
    }

    fun createNewProject(name: String = "Edit_${System.currentTimeMillis() % 10000}", presetFx: FxFilterType = FxFilterType.NONE) {
        undoStack.clear(); redoStack.clear()
        val p = StudioProject(name = name)
        _project.value = p
        _selectedClipId.value = null
        _playheadMs.value = 0L
        _compositionVersion.value++
        if (presetFx != FxFilterType.NONE) _statusMessage.value = "Template ready ($presetFx) — Import media to apply!"
    }

    fun openProject(p: StudioProject) {
        undoStack.clear(); redoStack.clear()
        _project.value = p
        p.tracks.flatMap { it.clips }.forEach(::syncUniform)
        _selectedClipId.value = p.tracks.firstOrNull()?.clips?.firstOrNull()?.id
        _playheadMs.value = 0L
        _compositionVersion.value++
    }

    private fun commit(rebuildGraph: Boolean = true, mutator: (StudioProject) -> StudioProject) {
        undoStack.addLast(_project.value)
        if (undoStack.size > 35) undoStack.removeFirst()
        redoStack.clear()
        val next = mutator(_project.value).copy(updatedAtMs = System.currentTimeMillis())
        _project.value = next
        if (rebuildGraph) _compositionVersion.value++
        viewModelScope.launch {
            store.saveProject(next)
            _projects.value = store.loadAllProjects()
        }
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(_project.value)
        _project.value = prev
        prev.tracks.flatMap { it.clips }.forEach(::syncUniform)
        _compositionVersion.value++
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(_project.value)
        _project.value = next
        next.tracks.flatMap { it.clips }.forEach(::syncUniform)
        _compositionVersion.value++
    }

    fun importMediaUri(uri: Uri, type: TrackType, label: String = type.name) {
        val dur = if (type == TrackType.IMAGE) 3500L else MediaProbe.getDurationMs(appContext, uri, 6000L)
        val clip = TimelineClip(
            trackType = type,
            sourceUri = uri.toString(),
            displayName = label,
            sourceDurationMs = dur
        )
        syncUniform(clip)
        commit { proj ->
            val track = proj.tracks.first { it.type == type }
            val startAt = track.clips.maxOfOrNull { it.timelineStartMs + it.effectiveDurationMs } ?: 0L
            val placed = clip.copy(timelineStartMs = startAt)
            _selectedClipId.value = placed.id
            proj.copy(tracks = proj.tracks.map { t -> if (t.id == track.id) t.copy(clips = t.clips + placed) else t })
        }
        if (type == TrackType.VIDEO) {
            viewModelScope.launch {
                val proxy = ProxyGenerator.generate540pProxy(appContext, clip)
                if (proxy != null) {
                    _project.value = updateClip(_project.value, clip.id) { it.copy(proxyUri = proxy) }
                    store.saveProject(_project.value)
                }
            }
        }
    }

    fun runAutoCutOnVideo(uri: Uri) {
        viewModelScope.launch {
            _statusMessage.value = "Detecting scene cuts..."
            val dur = MediaProbe.getDurationMs(appContext, uri, 8000L)
            val cuts = SceneDetector.detectCutTimestampsMs(appContext, uri, dur)
            val boundaries = (listOf(0L) + cuts + listOf(dur)).distinct().sorted()
            createNewProject("AutoCut_${System.currentTimeMillis() % 1000}")
            commit { proj ->
                val newClips = boundaries.zipWithNext().mapNotNull { (s, e) ->
                    if (e - s < 350L) null
                    else TimelineClip(
                        trackType = TrackType.VIDEO,
                        sourceUri = uri.toString(),
                        displayName = "Scene ${s / 1000}s",
                        sourceDurationMs = dur,
                        trimStartMs = s,
                        trimEndMs = e,
                        timelineStartMs = s
                    )
                }
                newClips.forEach(::syncUniform)
                proj.copy(tracks = proj.tracks.map { t ->
                    if (t.type == TrackType.VIDEO) t.copy(clips = newClips) else t
                })
            }
            _statusMessage.value = "AutoCut created ${cuts.size + 1} scenes!"
        }
    }

    fun addTextClip(text: String, colorHex: Long, sizeSp: Float) {
        if (text.isBlank()) return
        val clip = TimelineClip(
            trackType = TrackType.TEXT,
            sourceUri = "text://local",
            displayName = text.take(14),
            sourceDurationMs = 3000L,
            timelineStartMs = _playheadMs.value,
            textStyle = TextStyleParams(content = text, fontSizeSp = sizeSp, textColorHex = colorHex)
        )
        commit { proj ->
            proj.copy(tracks = proj.tracks.map { t ->
                if (t.type == TrackType.TEXT) t.copy(clips = t.clips + clip) else t
            })
        }
        _selectedClipId.value = clip.id
    }

    fun splitSelectedAtPlayhead() {
        val id = _selectedClipId.value ?: return
        val splitAt = _playheadMs.value
        commit { proj ->
            proj.copy(tracks = proj.tracks.map { t ->
                val idx = t.clips.indexOfFirst { it.id == id }
                if (idx == -1) t else {
                    val orig = t.clips[idx]
                    val local = splitAt - orig.timelineStartMs
                    if (local <= 150L || local >= orig.effectiveDurationMs - 150L) return@map t
                    val left = orig.copy(trimEndMs = orig.trimStartMs + local)
                    val right = orig.copy(id = UUID.randomUUID().toString(), trimStartMs = orig.trimStartMs + local, timelineStartMs = splitAt)
                    syncUniform(right)
                    val list = t.clips.toMutableList()
                    list.removeAt(idx); list.addAll(idx, listOf(left, right))
                    t.copy(clips = list)
                }
            })
        }
    }

    fun trimSelectedBy(deltaStartMs: Long, deltaEndMs: Long) {
        val id = _selectedClipId.value ?: return
        commit { proj ->
            updateClip(proj, id) { c ->
                val ns = (c.trimStartMs + deltaStartMs).coerceIn(0L, c.trimEndMs - 300L)
                val ne = (c.trimEndMs + deltaEndMs).coerceIn(ns + 300L, c.sourceDurationMs)
                c.copy(trimStartMs = ns, trimEndMs = ne)
            }
        }
    }

    fun rotateSelected90() {
        val id = _selectedClipId.value ?: return
        commit { proj -> updateClip(proj, id) { it.copy(rotationDeg = (it.rotationDeg + 90f) % 360f) } }
    }

    fun duplicateSelected() {
        val id = _selectedClipId.value ?: return
        commit { proj ->
            proj.copy(tracks = proj.tracks.map { t ->
                val orig = t.clips.firstOrNull { it.id == id } ?: return@map t
                val dup = orig.copy(id = UUID.randomUUID().toString(), timelineStartMs = orig.timelineStartMs + orig.effectiveDurationMs)
                syncUniform(dup)
                t.copy(clips = t.clips + dup)
            })
        }
    }

    fun setSpeedSelected(mult: Float) {
        val id = _selectedClipId.value ?: return
        commit { proj ->
            updateClip(proj, id) { it.copy(speedCurve = listOf(SpeedPoint(0f, mult), SpeedPoint(1f, mult))) }
        }
    }

    fun deleteSelected() {
        val id = _selectedClipId.value ?: return
        _selectedClipId.value = null
        commit { proj -> proj.copy(tracks = proj.tracks.map { t -> t.copy(clips = t.clips.filterNot { it.id == id }) }) }
    }

    fun updateLiveColor(clipId: String, color: ColorGradeParams) {
        val ref = liveUniformMap.getOrPut(clipId) { AtomicReference(ShaderUniformSnapshot()) }
        ref.set(ref.get().copy(color = color))
        _project.value = updateClip(_project.value, clipId) { it.copy(colorGrade = color) }
    }

    fun updateFx(clipId: String, fx: FxFilterType, intensity: Float) {
        val ref = liveUniformMap.getOrPut(clipId) { AtomicReference(ShaderUniformSnapshot()) }
        ref.set(ref.get().copy(fxType = fx, fxIntensity = intensity))
        _project.value = updateClip(_project.value, clipId) { it.copy(fxFilter = fx, fxIntensity = intensity) }
        viewModelScope.launch { store.saveProject(_project.value) }
    }

    fun updateChroma(clipId: String, chroma: ChromaKeyParams) {
        val ref = liveUniformMap.getOrPut(clipId) { AtomicReference(ShaderUniformSnapshot()) }
        ref.set(ref.get().copy(chroma = chroma))
        _project.value = updateClip(_project.value, clipId) { it.copy(chromaKey = chroma) }
    }

    fun updateMask(clipId: String, mask: MaskParams) {
        val ref = liveUniformMap.getOrPut(clipId) { AtomicReference(ShaderUniformSnapshot()) }
        ref.set(ref.get().copy(mask = mask))
        _project.value = updateClip(_project.value, clipId) { it.copy(mask = mask) }
    }

    fun updateAudioParams(clipId: String, volume: Float, fadeInMs: Long, fadeOutMs: Long) {
        commit { proj -> updateClip(proj, clipId) { it.copy(volume = volume, fadeInMs = fadeInMs, fadeOutMs = fadeOutMs) } }
    }

    fun addKeyframeAtPlayhead(clipId: String) {
        commit(rebuildGraph = false) { proj ->
            updateClip(proj, clipId) { c ->
                val offset = (_playheadMs.value - c.timelineStartMs).coerceAtLeast(0L)
                c.copy(keyframes = c.keyframes + Keyframe(timeOffsetMs = offset, scale = 1.15f))
            }
        }
        _statusMessage.value = "Keyframe added!"
    }

    fun detectBeatsOnVoiceoverFile(file: File) {
        viewModelScope.launch {
            val beats = BeatDetector.detectFromWavFile(file)
            commit(rebuildGraph = false) { it.copy(beatMarkers = beats) }
            _statusMessage.value = "Detected ${beats.size} beat markers!"
        }
    }

    fun stepFrame(player: Player?, dir: Int) {
        if (player == null) return
        val frameMs = (1000L / _project.value.targetFps.coerceAtLeast(1)).coerceAtLeast(16L)
        val target = (player.currentPosition + dir * frameMs).coerceIn(0L, player.duration.coerceAtLeast(0L))
        player.pause(); player.seekTo(target); _playheadMs.value = target
    }

    fun selectClip(id: String?) { _selectedClipId.value = id }
    fun setPlayhead(ms: Long) { _playheadMs.value = ms.coerceAtLeast(0L) }
    fun setZoom(pxPerSec: Float) { _zoomPxPerSec.value = pxPerSec.coerceIn(24f, 220f) }
    fun clearMessage() { _statusMessage.value = null }
    fun clearExportState() { _exportState.value = null }

    fun buildPreviewComposition(): Composition = compositionBuilder.build(
        project = _project.value, isPreviewMode = true, outputWidth = 720, outputHeight = 1280, liveUniformMap = liveUniformMap
    )

    fun startExport(res: ExportResolution, fps: Int) {
        val title = "${_project.value.name}_${res.label.replace(" ", "_")}"
        val comp = compositionBuilder.build(
            project = _project.value.copy(targetFps = fps),
            isPreviewMode = false,
            outputWidth = res.width,
            outputHeight = res.height,
            liveUniformMap = liveUniformMap
        )
        viewModelScope.launch {
            exportEngine.exportToGallery(comp, title).collect { st ->
                _exportState.value = st
                if (st is ExportProgressState.Completed) {
                    store.saveExportRecord(st.galleryUri, title)
                    _project.value = _project.value.copy(isDraft = false)
                    store.saveProject(_project.value)
                    refreshLibrary()
                }
            }
        }
    }

    private fun syncUniform(c: TimelineClip) {
        liveUniformMap[c.id] = AtomicReference(ShaderUniformSnapshot(c.colorGrade, c.fxFilter, c.fxIntensity, c.chromaKey, c.mask))
    }

    private fun updateClip(p: StudioProject, id: String, fn: (TimelineClip) -> TimelineClip): StudioProject =
        p.copy(tracks = p.tracks.map { t -> t.copy(clips = t.clips.map { c -> if (c.id == id) fn(c) else c }) })
}
