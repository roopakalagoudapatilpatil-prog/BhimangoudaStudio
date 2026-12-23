package com.bhimangouda.studio.ai

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import com.bhimangouda.studio.core.model.BeatMarker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

object SceneDetector {
    suspend fun detectCutTimestampsMs(context: Context, videoUri: Uri, durationMs: Long): List<Long> =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            val cuts = mutableListOf<Long>()
            try {
                retriever.setDataSource(context, videoUri)
                var prevBmp: Bitmap? = null
                var tMs = 0L
                while (tMs < durationMs) {
                    val frame = retriever.getScaledFrameAtTime(
                        tMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        64,
                        36
                    )
                    if (frame != null && prevBmp != null && normalizedMad(prevBmp, frame) > 0.28f) {
                        cuts += tMs
                    }
                    prevBmp?.recycle()
                    prevBmp = frame
                    tMs += 500L
                }
                prevBmp?.recycle()
            } finally {
                retriever.release()
            }
            cuts
        }

    private fun normalizedMad(a: Bitmap, b: Bitmap): Float {
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        var diff = 0L
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p1 = a.getPixel(x, y)
                val p2 = b.getPixel(x, y)
                diff += abs(((p1 shr 16) and 0xFF) - ((p2 shr 16) and 0xFF))
                diff += abs(((p1 shr 8) and 0xFF) - ((p2 shr 8) and 0xFF))
                diff += abs((p1 and 0xFF) - (p2 and 0xFF))
            }
        }
        return diff / (w * h * 3f * 255f)
    }
}

object BeatDetector {
    suspend fun detectFromWavFile(wavFile: File): List<BeatMarker> = withContext(Dispatchers.IO) {
        if (!wavFile.exists() || wavFile.length() <= 44L) return@withContext emptyList()
        val bytes = wavFile.readBytes()
        val sampleCount = (bytes.size - 44) / 2
        val shorts = ShortArray(sampleCount)
        for (i in 0 until sampleCount) {
            val lo = bytes[44 + i * 2].toInt() and 0xFF
            val hi = bytes[44 + i * 2 + 1].toInt()
            shorts[i] = ((hi shl 8) or lo).toShort()
        }
        detectBeats(shorts, 44100)
    }

    fun detectBeats(pcmSamples: ShortArray, sampleRate: Int = 44100): List<BeatMarker> {
        val windowSize = 1024
        val energies = mutableListOf<Float>()
        var i = 0
        while (i + windowSize <= pcmSamples.size) {
            var sumSq = 0.0
            for (j in 0 until windowSize) {
                val s = pcmSamples[i + j].toDouble()
                sumSq += s * s
            }
            energies += sqrt(sumSq / windowSize).toFloat()
            i += windowSize
        }
        val beats = mutableListOf<BeatMarker>()
        val history = 43
        var lastBeatMs = -250L
        for (idx in history until energies.size) {
            val avg = energies.subList(idx - history, idx).average().toFloat()
            val cur = energies[idx]
            val tMs = (idx.toLong() * windowSize * 1000L) / sampleRate
            if (cur > avg * 1.45f && cur > 1200f && (tMs - lastBeatMs) >= 250L) {
                beats += BeatMarker(tMs, (cur / avg).coerceIn(1f, 3f))
                lastBeatMs = tMs
            }
        }
        return beats
    }
}

class VoiceoverRecorder(private val context: Context) {
    private var recorder: AudioRecord? = null
    @Volatile private var isRecording = false
    private var outFile: File? = null
    private var startedAtMs = 0L

    @SuppressLint("MissingPermission")
    fun startRecording(): File? {
        val sampleRate = 44100
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
        if (rec.state != AudioRecord.STATE_INITIALIZED) return null

        val dir = File(context.filesDir, "voiceovers").apply { mkdirs() }
        val file = File(dir, "vo_${System.currentTimeMillis()}.wav")
        outFile = file
        recorder = rec
        isRecording = true
        startedAtMs = System.currentTimeMillis()
        rec.startRecording()

        thread(name = "VoiceoverThread") {
            RandomAccessFile(file, "rw").use { raf ->
                raf.write(ByteArray(44))
                val buf = ByteArray(minBuf)
                var totalAudioBytes = 0L
                while (isRecording) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        raf.write(buf, 0, read)
                        totalAudioBytes += read
                    }
                }
                writeWavHeader(raf, totalAudioBytes, sampleRate, 1, 16)
            }
        }
        return file
    }

    fun stopRecording(): Pair<File, Long>? {
        isRecording = false
        runCatching { recorder?.stop(); recorder?.release() }
        recorder = null
        val file = outFile ?: return null
        val dur = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(500L)
        return file to dur
    }

    private fun writeWavHeader(raf: RandomAccessFile, audioLen: Long, sampleRate: Int, channels: Int, bits: Int) {
        val byteRate = sampleRate * channels * bits / 8
        val dataLen = audioLen + 36
        raf.seek(0)
        raf.writeBytes("RIFF")
        raf.writeInt(Integer.reverseBytes(dataLen.toInt()))
        raf.writeBytes("WAVEfmt ")
        raf.writeInt(Integer.reverseBytes(16))
        raf.writeShort(java.lang.Short.reverseBytes(1.toShort()).toInt())
        raf.writeShort(java.lang.Short.reverseBytes(channels.toShort()).toInt())
        raf.writeInt(Integer.reverseBytes(sampleRate))
        raf.writeInt(Integer.reverseBytes(byteRate))
        raf.writeShort(java.lang.Short.reverseBytes((channels * bits / 8).toShort()).toInt())
        raf.writeShort(java.lang.Short.reverseBytes(bits.toShort()).toInt())
        raf.writeBytes("data")
        raf.writeInt(Integer.reverseBytes(audioLen.toInt()))
    }
}

object MediaProbe {
    fun getDurationMs(context: Context, uri: Uri, fallbackMs: Long = 5000L): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: fallbackMs
        } catch (_: Exception) {
            fallbackMs
        } finally {
            r.release()
        }
    }
}
