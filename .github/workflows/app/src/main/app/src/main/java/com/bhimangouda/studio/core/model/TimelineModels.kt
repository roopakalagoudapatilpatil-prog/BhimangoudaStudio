package com.bhimangouda.studio.core.model

import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.cos

enum class TrackType { VIDEO, OVERLAY, IMAGE, TEXT, AUDIO }
enum class FxFilterType { NONE, CINEMATIC, GLITCH, RGB_SPLIT, VHS, FILM_GRAIN, MOTION_BLUR, LIGHT_LEAK, BLUR }
enum class TransitionType { NONE, CROSS_DISSOLVE, ZOOM_IN, SLIDE_LEFT }
enum class MaskShape { NONE, CIRCLE, RECTANGLE }
enum class EasingType { LINEAR, EASE_IN_OUT }

@Serializable
data class Keyframe(
    val id: String = UUID.randomUUID().toString(),
    val timeOffsetMs: Long,
    val posX: Float = 0f,
    val posY: Float = 0f,
    val scale: Float = 1f,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val easing: EasingType = EasingType.EASE_IN_OUT
)

@Serializable
data class ColorGradeParams(
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val sharpen: Float = 0f,
    val fade: Float = 0f,
    val vignette: Float = 0f,
    val curveGamma: Float = 1f
)

@Serializable
data class ChromaKeyParams(
    val enabled: Boolean = false,
    val keyColorRgb: Int = 0xFF00FF00.toInt(),
    val similarity: Float = 0.25f,
    val smoothness: Float = 0.08f
)

@Serializable
data class MaskParams(
    val shape: MaskShape = MaskShape.NONE,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radiusOrWidth: Float = 0.4f,
    val feather: Float = 0.05f
)

@Serializable
data class SpeedPoint(
    val normalizedPosition: Float,
    val speedMultiplier: Float
)

@Serializable
data class TextStyleParams(
    val content: String,
    val fontSizeSp: Float = 28f,
    val textColorHex: Long = 0xFFFFFFFF,
    val outlineColorHex: Long = 0xFF000000,
    val shadowRadius: Float = 6f,
    val animationPreset: String = "FADE_POP"
)

@Serializable
data class TimelineClip(
    val id: String = UUID.randomUUID().toString(),
    val trackType: TrackType,
    val sourceUri: String,
    val proxyUri: String? = null,
    val displayName: String,
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = sourceDurationMs,
    val timelineStartMs: Long = 0L,
    val rotationDeg: Float = 0f,
    val volume: Float = 1f,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val isFreezeFrame: Boolean = false,
    val colorGrade: ColorGradeParams = ColorGradeParams(),
    val fxFilter: FxFilterType = FxFilterType.NONE,
    val fxIntensity: Float = 0.6f,
    val transitionIn: TransitionType = TransitionType.NONE,
    val chromaKey: ChromaKeyParams = ChromaKeyParams(),
    val mask: MaskParams = MaskParams(),
    val speedCurve: List<SpeedPoint> = listOf(SpeedPoint(0f, 1f), SpeedPoint(1f, 1f)),
    val keyframes: List<Keyframe> = emptyList(),
    val textStyle: TextStyleParams? = null
) {
    val effectiveDurationMs: Long
        get() {
            val avgSpeed = speedCurve.map { it.speedMultiplier }.average().toFloat().coerceAtLeast(0.1f)
            return ((trimEndMs - trimStartMs).coerceAtLeast(100L) / avgSpeed).toLong()
        }
}

@Serializable
data class TimelineTrack(
    val id: String = UUID.randomUUID().toString(),
    val type: TrackType,
    val label: String,
    val isMuted: Boolean = false,
    val clips: List<TimelineClip> = emptyList()
)

@Serializable
data class BeatMarker(val timeMs: Long, val strength: Float)

@Serializable
data class StudioProject(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Project_${System.currentTimeMillis() % 10000}",
    val aspectRatio: String = "9:16",
    val targetFps: Int = 30,
    val isDraft: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val tracks: List<TimelineTrack> = defaultTracks(),
    val beatMarkers: List<BeatMarker> = emptyList()
) {
    val totalDurationMs: Long
        get() = tracks.flatMap { it.clips }
            .maxOfOrNull { it.timelineStartMs + it.effectiveDurationMs } ?: 0L

    companion object {
        fun defaultTracks(): List<TimelineTrack> = listOf(
            TimelineTrack(type = TrackType.VIDEO, label = "Video"),
            TimelineTrack(type = TrackType.OVERLAY, label = "Overlay"),
            TimelineTrack(type = TrackType.IMAGE, label = "Image"),
            TimelineTrack(type = TrackType.TEXT, label = "Text"),
            TimelineTrack(type = TrackType.AUDIO, label = "Audio")
        )
    }
}

object KeyframeInterpolator {
    fun evaluateAt(keyframes: List<Keyframe>, clipLocalTimeMs: Long): Keyframe? {
        if (keyframes.isEmpty()) return null
        val sorted = keyframes.sortedBy { it.timeOffsetMs }
        if (clipLocalTimeMs <= sorted.first().timeOffsetMs) return sorted.first()
        if (clipLocalTimeMs >= sorted.last().timeOffsetMs) return sorted.last()
        val nextIdx = sorted.indexOfFirst { it.timeOffsetMs >= clipLocalTimeMs }
        val prev = sorted[nextIdx - 1]
        val next = sorted[nextIdx]
        val span = (next.timeOffsetMs - prev.timeOffsetMs).coerceAtLeast(1L).toFloat()
        val rawT = ((clipLocalTimeMs - prev.timeOffsetMs) / span).coerceIn(0f, 1f)
        val t = if (next.easing == EasingType.LINEAR) rawT else (1f - cos(rawT * Math.PI.toFloat())) / 2f
        return Keyframe(
            timeOffsetMs = clipLocalTimeMs,
            posX = prev.posX + (next.posX - prev.posX) * t,
            posY = prev.posY + (next.posY - prev.posY) * t,
            scale = prev.scale + (next.scale - prev.scale) * t,
            rotationDeg = prev.rotationDeg + (next.rotationDeg - prev.rotationDeg) * t,
            opacity = prev.opacity + (next.opacity - prev.opacity) * t
        )
    }
}
