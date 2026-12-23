package com.bhimangouda.studio.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import android.opengl.GLES20
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.bhimangouda.studio.core.model.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.abs

data class ShaderUniformSnapshot(
    val color: ColorGradeParams = ColorGradeParams(),
    val fxType: FxFilterType = FxFilterType.NONE,
    val fxIntensity: Float = 0.6f,
    val chroma: ChromaKeyParams = ChromaKeyParams(),
    val mask: MaskParams = MaskParams()
)

@UnstableApi
class VolumeFadeAudioProcessor(
    private val volume: Float,
    private val fadeInMs: Long,
    private val fadeOutMs: Long,
    private val clipDurationMs: Long
) : BaseAudioProcessor() {

    private var processedFrames: Long = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat
        else AudioProcessor.AudioFormat.NOT_SUPPORTED
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining).order(ByteOrder.nativeOrder())
        val bytesPerFrame = inputAudioFormat.bytesPerFrame.coerceAtLeast(2)
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)

        while (inputBuffer.remaining() >= 2 * channels) {
            val posMs = (processedFrames * 1000L) / sampleRate
            var gain = volume
            if (fadeInMs > 0L && posMs < fadeInMs) {
                gain *= (posMs.toFloat() / fadeInMs).coerceIn(0f, 1f)
            }
            if (fadeOutMs > 0L && posMs > (clipDurationMs - fadeOutMs)) {
                val rem = (clipDurationMs - posMs).coerceAtLeast(0L)
                gain *= (rem.toFloat() / fadeOutMs).coerceIn(0f, 1f)
            }
            for (ch in 0 until channels) {
                val sample = inputBuffer.short
                val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out.putShort(scaled.toShort())
            }
            processedFrames++
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    override fun onReset() {
        processedFrames = 0L
    }
}

@UnstableApi
class StudioMasterGlEffect(
    private val uniformStateRef: AtomicReference<ShaderUniformSnapshot>
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return StudioMasterShaderProgram(useHdr, uniformStateRef)
    }
}

@UnstableApi
private class StudioMasterShaderProgram(
    useHdr: Boolean,
    private val uniformStateRef: AtomicReference<ShaderUniformSnapshot>
) : BaseGlShaderProgram(useHdr, 1) {

    private val glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
    private var outputWidth = 1
    private var outputHeight = 1

    init {
        glProgram.setBufferAttribute(
            "aFramePosition",
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
        )
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        outputWidth = inputWidth.coerceAtLeast(1)
        outputHeight = inputHeight.coerceAtLeast(1)
        return Size(outputWidth, outputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val state = uniformStateRef.get()
        val timeSec = (presentationTimeUs / 1_000_000.0).toFloat()

        glProgram.use()
        glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
        glProgram.setFloatsUniform("uTexelSize", floatArrayOf(1f / outputWidth, 1f / outputHeight))
        glProgram.setFloatUniform("uTime", timeSec)

        glProgram.setFloatUniform("uBrightness", state.color.brightness)
        glProgram.setFloatUniform("uContrast", state.color.contrast)
        glProgram.setFloatUniform("uSaturation", state.color.saturation)
        glProgram.setFloatUniform("uTemp", state.color.temperature)
        glProgram.setFloatUniform("uTint", state.color.tint)
        glProgram.setFloatUniform("uHighlights", state.color.highlights)
        glProgram.setFloatUniform("uShadows", state.color.shadows)
        glProgram.setFloatUniform("uFade", state.color.fade)
        glProgram.setFloatUniform("uVignette", state.color.vignette)
        glProgram.setFloatUniform("uGamma", state.color.curveGamma)
        glProgram.setFloatUniform("uSharpen", state.color.sharpen)

        glProgram.setIntUniform("uFxMode", state.fxType.ordinal)
        glProgram.setFloatUniform("uFxIntensity", state.fxIntensity)

        glProgram.setIntUniform("uChromaEnabled", if (state.chroma.enabled) 1 else 0)
        val r = ((state.chroma.keyColorRgb shr 16) and 0xFF) / 255f
        val g = ((state.chroma.keyColorRgb shr 8) and 0xFF) / 255f
        val b = (state.chroma.keyColorRgb and 0xFF) / 255f
        glProgram.setFloatsUniform("uChromaColor", floatArrayOf(r, g, b))
        glProgram.setFloatUniform("uChromaSim", state.chroma.similarity)
        glProgram.setFloatUniform("uChromaSmooth", state.chroma.smoothness)

        glProgram.setIntUniform("uMaskShape", state.mask.shape.ordinal)
        glProgram.setFloatsUniform("uMaskCenter", floatArrayOf(state.mask.centerX, state.mask.centerY))
        glProgram.setFloatUniform("uMaskRadius", state.mask.radiusOrWidth)
        glProgram.setFloatUniform("uMaskFeather", state.mask.feather)

        glProgram.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }

    override fun release() {
        super.release()
        glProgram.delete()
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aFramePosition;
            varying vec2 vTexSamplingCoord;
            void main() {
                gl_Position = aFramePosition;
                vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform vec2 uTexelSize;
            uniform float uTime;
            uniform float uBrightness;
            uniform float uContrast;
            uniform float uSaturation;
            uniform float uTemp;
            uniform float uTint;
            uniform float uHighlights;
            uniform float uShadows;
            uniform float uFade;
            uniform float uVignette;
            uniform float uGamma;
            uniform float uSharpen;
            uniform int uFxMode;
            uniform float uFxIntensity;
            uniform int uChromaEnabled;
            uniform vec3 uChromaColor;
            uniform float uChromaSim;
            uniform float uChromaSmooth;
            uniform int uMaskShape;
            uniform vec2 uMaskCenter;
            uniform float uMaskRadius;
            uniform float uMaskFeather;
            varying vec2 vTexSamplingCoord;

            float rand(vec2 co) {
                return fract(sin(dot(co, vec2(12.9898, 78.233))) * 43758.5453);
            }

            void main() {
                vec2 uv = vTexSamplingCoord;
                if (uFxMode == 2) {
                    float band = step(0.85, rand(vec2(floor(uv.y * 24.0), floor(uTime * 16.0))));
                    uv.x += band * (rand(vec2(uTime, uv.y)) - 0.5) * 0.08 * uFxIntensity;
                } else if (uFxMode == 4) {
                    uv.x += sin(uv.y * 60.0 + uTime * 18.0) * 0.004 * uFxIntensity;
                }

                vec4 baseSample = texture2D(uTexSampler, clamp(uv, 0.0, 1.0));
                vec3 col = baseSample.rgb;

                if (uFxMode == 3 || uFxMode == 2) {
                    float shift = 0.008 * uFxIntensity;
                    col.r = texture2D(uTexSampler, clamp(uv + vec2(shift, 0.0), 0.0, 1.0)).r;
                    col.b = texture2D(uTexSampler, clamp(uv - vec2(shift, 0.0), 0.0, 1.0)).b;
                } else if (uFxMode == 6) {
                    vec2 mOff = vec2(uTexelSize.x * 6.0 * uFxIntensity, 0.0);
                    col = (col + texture2D(uTexSampler, clamp(uv + mOff, 0.0, 1.0)).rgb
                               + texture2D(uTexSampler, clamp(uv - mOff, 0.0, 1.0)).rgb) / 3.0;
                } else if (uFxMode == 8) {
                    vec2 off = uTexelSize * (3.5 * uFxIntensity);
                    col = (col + texture2D(uTexSampler, clamp(uv + vec2(off.x, 0.0), 0.0, 1.0)).rgb
                               + texture2D(uTexSampler, clamp(uv - vec2(off.x, 0.0), 0.0, 1.0)).rgb
                               + texture2D(uTexSampler, clamp(uv + vec2(0.0, off.y), 0.0, 1.0)).rgb
                               + texture2D(uTexSampler, clamp(uv - vec2(0.0, off.y), 0.0, 1.0)).rgb) * 0.2;
                }

                if (uSharpen > 0.01) {
                    vec3 blurSample = (
                        texture2D(uTexSampler, clamp(uv + vec2(uTexelSize.x, 0.0), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - vec2(uTexelSize.x, 0.0), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv + vec2(0.0, uTexelSize.y), 0.0, 1.0)).rgb +
                        texture2D(uTexSampler, clamp(uv - vec2(0.0, uTexelSize.y), 0.0, 1.0)).rgb
                    ) * 0.25;
                    col += (col - blurSample) * (uSharpen * 1.4);
                }

                col.r += uTemp * 0.12;
                col.b -= uTemp * 0.12;
                col.g += uTint * 0.10;

                float lum = dot(col, vec3(0.299, 0.587, 0.114));
                col += uShadows * (1.0 - smoothstep(0.0, 0.5, lum)) * 0.25;
                col += uHighlights * smoothstep(0.5, 1.0, lum) * 0.25;

                col += uBrightness;
                col = (col - 0.5) * uContrast + 0.5;
                col = pow(clamp(col, 0.0, 1.0), vec3(1.0 / max(uGamma, 0.1)));
                float gray = dot(col, vec3(0.299, 0.587, 0.114));
                col = mix(vec3(gray), col, uSaturation);
                col = mix(col, vec3(0.12, 0.13, 0.16), uFade);

                if (uFxMode == 1) {
                    col = mix(col, vec3(col.r * 1.12, col.g * 0.98, col.b * 0.88 + (1.0 - lum) * 0.12), uFxIntensity);
                } else if (uFxMode == 5) {
                    col += (rand(uv + fract(uTime)) - 0.5) * 0.14 * uFxIntensity;
                } else if (uFxMode == 7) {
                    float leak = smoothstep(0.8, 0.0, distance(uv, vec2(0.15, 0.85)));
                    col += vec3(1.0, 0.45, 0.15) * leak * 0.45 * uFxIntensity;
                }

                if (uVignette > 0.01) {
                    float dist = distance(uv, vec2(0.5, 0.5));
                    col *= 1.0 - smoothstep(0.35, 0.85, dist) * uVignette;
                }

                float alpha = baseSample.a;
                if (uChromaEnabled == 1) {
                    float d = distance(baseSample.rgb, uChromaColor);
                    alpha *= smoothstep(uChromaSim, uChromaSim + uChromaSmooth, d);
                }
                if (uMaskShape == 1) {
                    float md = distance(uv, uMaskCenter);
                    alpha *= 1.0 - smoothstep(uMaskRadius - uMaskFeather, uMaskRadius + uMaskFeather, md);
                } else if (uMaskShape == 2) {
                    vec2 box = abs(uv - uMaskCenter);
                    float edge = max(box.x, box.y);
                    alpha *= 1.0 - smoothstep(uMaskRadius - uMaskFeather, uMaskRadius + uMaskFeather, edge);
                }

                gl_FragColor = vec4(clamp(col * alpha, 0.0, 1.0), alpha);
            }
        """
    }
}

@UnstableApi
class CompositionBuilder {

    fun build(
        project: StudioProject,
        isPreviewMode: Boolean,
        outputWidth: Int,
        outputHeight: Int,
        liveUniformMap: Map<String, AtomicReference<ShaderUniformSnapshot>>
    ): Composition {
        val sequences = mutableListOf<EditedMediaItemSequence>()
        val mainClips = project.tracks
            .filter { it.type == TrackType.VIDEO || it.type == TrackType.IMAGE }
            .flatMap { it.clips }
            .sortedBy { it.timelineStartMs }

        val textClips = project.tracks.firstOrNull { it.type == TrackType.TEXT }?.clips.orEmpty()

        val mainVideoItems = mainClips.map { clip ->
            toEditedVideoItem(
                clip = clip,
                textOverlays = textClips,
                useProxy = isPreviewMode,
                outputWidth = outputWidth,
                outputHeight = outputHeight,
                uniformRef = liveUniformMap[clip.id] ?: AtomicReference(
                    ShaderUniformSnapshot(clip.colorGrade, clip.fxFilter, clip.fxIntensity, clip.chromaKey, clip.mask)
                )
            )
        }
        if (mainVideoItems.isNotEmpty()) {
            sequences += EditedMediaItemSequence.withAudioAndVideoFrom(mainVideoItems)
        }

        val audioTrack = project.tracks.firstOrNull { it.type == TrackType.AUDIO }
        if (audioTrack != null && !audioTrack.isMuted && audioTrack.clips.isNotEmpty()) {
            val audioItems = audioTrack.clips.map { clip ->
                val mediaItem = MediaItem.Builder()
                    .setUri(Uri.parse(clip.sourceUri))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(clip.trimStartMs)
                            .setEndPositionMs(clip.trimEndMs)
                            .build()
                    ).build()
                EditedMediaItem.Builder(mediaItem)
                    .setRemoveVideo(true)
                    .setEffects(Effects(buildAudioProcessors(clip), emptyList()))
                    .build()
            }
            sequences += EditedMediaItemSequence.withAudioFrom(audioItems)
        }

        return Composition.Builder(sequences)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
    }

    private fun toEditedVideoItem(
        clip: TimelineClip,
        textOverlays: List<TimelineClip>,
        useProxy: Boolean,
        outputWidth: Int,
        outputHeight: Int,
        uniformRef: AtomicReference<ShaderUniformSnapshot>
    ): EditedMediaItem {
        val chosenUri = if (useProxy && clip.proxyUri != null) clip.proxyUri else clip.sourceUri
        val mediaItemBuilder = MediaItem.Builder().setUri(Uri.parse(chosenUri))

        if (clip.trackType == TrackType.IMAGE) {
            mediaItemBuilder.setImageDurationMs(clip.effectiveDurationMs)
        } else {
            mediaItemBuilder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.trimStartMs)
                    .setEndPositionMs(clip.trimEndMs)
                    .build()
            )
        }

        val videoEffects = mutableListOf<Effect>()
        if (clip.rotationDeg != 0f) {
            videoEffects += ScaleAndRotateTransformation.Builder().setRotationDegrees(clip.rotationDeg).build()
        }
        videoEffects += StudioMasterGlEffect(uniformRef)
        videoEffects += Presentation.createForWidthAndHeight(outputWidth, outputHeight, Presentation.LAYOUT_SCALE_TO_FIT)

        val activeTexts = textOverlays.filter { txt ->
            val tStart = txt.timelineStartMs
            val tEnd = tStart + txt.effectiveDurationMs
            val cStart = clip.timelineStartMs
            val cEnd = cStart + clip.effectiveDurationMs
            tStart < cEnd && tEnd > cStart
        }
        if (activeTexts.isNotEmpty()) {
            val overlays = activeTexts.mapNotNull { txt ->
                val style = txt.textStyle ?: return@mapNotNull null
                val spannable = SpannableString(style.content).apply {
                    setSpan(ForegroundColorSpan(style.textColorHex.toInt()), 0, length, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val settings = StaticOverlaySettings.Builder().setOverlayFrameAnchor(0f, -0.6f).build()
                TextOverlay.createStaticTextOverlay(spannable, settings) as TextureOverlay
            }
            if (overlays.isNotEmpty()) videoEffects += OverlayEffect(overlays)
        }

        val speedProvider = object : SpeedProvider {
            override fun getSpeed(presentationTimeUs: Long): Float {
                if (clip.speedCurve.isEmpty()) return 1f
                val clipDurUs = ((clip.trimEndMs - clip.trimStartMs).coerceAtLeast(1L)) * 1000f
                val norm = (presentationTimeUs / clipDurUs).coerceIn(0f, 1f)
                val match = clip.speedCurve.minByOrNull { abs(it.normalizedPosition - norm) }
                return (match?.speedMultiplier ?: 1f).coerceIn(0.25f, 8f)
            }
            override fun getNextSpeedChangeTimeUs(presentationTimeUs: Long): Long = C.TIME_UNSET
        }

        val builder = EditedMediaItem.Builder(mediaItemBuilder.build())
            .setSpeed(speedProvider)
            .setEffects(Effects(buildAudioProcessors(clip), videoEffects))

        if (clip.trackType == TrackType.IMAGE) {
            builder.setDurationUs(clip.effectiveDurationMs * 1000L).setFrameRate(30)
        }
        return builder.build()
    }

    private fun buildAudioProcessors(clip: TimelineClip): List<AudioProcessor> {
        return if (clip.volume == 1f && clip.fadeInMs == 0L && clip.fadeOutMs == 0L) emptyList()
        else listOf(VolumeFadeAudioProcessor(clip.volume, clip.fadeInMs, clip.fadeOutMs, clip.effectiveDurationMs))
    }
}

@UnstableApi
object ProxyGenerator {
    suspend fun generate540pProxy(context: Context, clip: TimelineClip): String? = suspendCancellableCoroutine { cont ->
        if (clip.trackType != TrackType.VIDEO) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val dir = File(context.cacheDir, "proxies").apply { mkdirs() }
        val outFile = File(dir, "${clip.id}.mp4")
        if (outFile.exists()) {
            cont.resume(Uri.fromFile(outFile).toString())
            return@suspendCancellableCoroutine
        }
        Handler(Looper.getMainLooper()).post {
            val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.parse(clip.sourceUri)))
                .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(540))))
                .build()
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setEncoderFactory(DefaultEncoderFactory.Builder(context).setEnableFallback(true).build())
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (cont.isActive) cont.resume(Uri.fromFile(outFile).toString())
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        outFile.delete()
                        if (cont.isActive) cont.resume(null)
                    }
                })
                .build()
            transformer.start(item, outFile.absolutePath)
            cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
        }
    }
}

enum class ExportResolution(val label: String, val width: Int, val height: Int) {
    HD_720P("720p HD", 720, 1280),
    FHD_1080P("1080p FHD", 1080, 1920),
    QHD_2K("2K QHD", 1440, 2560),
    UHD_4K("4K UHD", 2160, 3840)
}

data class DeviceExportCapabilities(
    val supportedResolutions: List<ExportResolution>,
    val supportedFps: List<Int>
)

sealed interface ExportProgressState {
    data class Running(val percent: Int) : ExportProgressState
    data class Completed(val galleryUri: String, val fileSizeMb: Float) : ExportProgressState
    data class Failed(val reason: String) : ExportProgressState
}

object HardwareCapabilityProber {
    fun probe(): DeviceExportCapabilities {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val avcEncoders = codecs.filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MimeTypes.VIDEO_H264, true) } }
        var maxDim = 1920
        var maxFps = 30
        avcEncoders.forEach { info ->
            val caps = info.getCapabilitiesForType(MimeTypes.VIDEO_H264).videoCapabilities ?: return@forEach
            maxDim = maxOf(maxDim, caps.supportedWidths.upper, caps.supportedHeights.upper)
            if (caps.areSizeAndRateSupported(1920, 1080, 60.0)) maxFps = 60
        }
        val resolutions = ExportResolution.entries.filter { maxOf(it.width, it.height) <= maxDim }
        val fps = buildList { add(24); add(30); if (maxFps >= 60) add(60) }
        return DeviceExportCapabilities(resolutions, fps)
    }
}

@UnstableApi
class ExportEngine(private val context: Context) {

    fun exportToGallery(composition: Composition, title: String): Flow<ExportProgressState> = callbackFlow {
        val tempFile = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val mainHandler = Handler(Looper.getMainLooper())
        val progressHolder = ProgressHolder()
        var isFinished = false
        var transformerRef: Transformer? = null

        val pollRunnable = object : Runnable {
            override fun run() {
                if (isFinished) return
                val t = transformerRef
                if (t != null && t.getProgress(progressHolder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    trySend(ExportProgressState.Running(progressHolder.progress))
                }
                mainHandler.postDelayed(this, 250L)
            }
        }

        mainHandler.post {
            val encoderFactory = DefaultEncoderFactory.Builder(context).setEnableFallback(true).build()
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        isFinished = true
                        val savedUri = moveFileToMediaStore(tempFile, title)
                        val mb = exportResult.fileSizeBytes.coerceAtLeast(0L) / (1024f * 1024f)
                        trySend(ExportProgressState.Completed(savedUri ?: tempFile.absolutePath, mb))
                        close()
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        isFinished = true
                        tempFile.delete()
                        trySend(ExportProgressState.Failed("${exportException.errorCodeName}: ${exportException.message}"))
                        close()
                    }
                })
                .build()
            transformerRef = transformer
            transformer.start(composition, tempFile.absolutePath)
            mainHandler.post(pollRunnable)
        }

        awaitClose {
            isFinished = true
            mainHandler.removeCallbacks(pollRunnable)
            mainHandler.post { transformerRef?.cancel() }
        }
    }

    private fun moveFileToMediaStore(source: File, title: String): String? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$title.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/BhimangoudaStudio")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { out ->
            source.inputStream().use { input -> input.copyTo(out) }
        }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        source.delete()
        return uri.toString()
    }
}
