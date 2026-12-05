package lu.aaf.voicenotes

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sqrt

/**
 * Continuous microphone capture (16 kHz mono PCM) cut into WAV files with no gap between
 * segments. With smartCut, a segment ends at the first short pause after the target length
 * (at most +8 s), so words are rarely split across two segments.
 */
class SegmentRecorder(
    private val outDir: File,
    private val targetSeconds: Int,
    private val smartCut: Boolean,
    private val onSegment: (Segment) -> Unit,
    private val onLevel: (Float) -> Unit = {},
) {
    data class Segment(val file: File, val index: Int, val startedAtMs: Long, val durationMs: Long, val rms: Double, val voicedMs: Long)

    @Volatile private var running = false
    private var thread: Thread? = null

    val isRunning get() = running

    @SuppressLint("MissingPermission") // checked by the caller before start()
    fun start() {
        if (running) return
        outDir.mkdirs()
        running = true
        thread = Thread({ loop() }, "SegmentRecorder").also { it.start() }
    }

    /** Stops capture; the current partial segment is flushed as a last segment. */
    fun stop() {
        running = false
        thread?.join(3000)
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val frame = SAMPLE_RATE / 10 // 100 ms of samples
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, frame * 2 * 4),
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord init failed")
            running = false
            return
        }
        val buf = ShortArray(frame)
        var index = 0
        var writer: WavWriter? = null
        var segStart = 0L
        var samplesInSeg = 0L
        var sumSquares = 0.0
        var quietFrames = 0
        var voicedFrames = 0
        val target = targetSeconds * SAMPLE_RATE.toLong()
        val hardMax = (targetSeconds + 8) * SAMPLE_RATE.toLong()

        fun closeSegment() {
            val w = writer ?: return
            w.close()
            writer = null
            if (samplesInSeg < SAMPLE_RATE / 2) { w.file.delete(); return } // < 0.5 s: drop
            val rms = sqrt(sumSquares / samplesInSeg)
            // Final name carries what the uploader needs: index, start time, voiced duration.
            val done = File(outDir, "seg_%05d_%d_%d.wav".format(index, segStart, voicedFrames * 100L))
            w.file.renameTo(done)
            onSegment(Segment(done, index, segStart, samplesInSeg * 1000 / SAMPLE_RATE, rms, voicedFrames * 100L))
        }

        try {
            record.startRecording()
            while (running) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (writer == null) {
                    index++
                    segStart = System.currentTimeMillis()
                    samplesInSeg = 0; sumSquares = 0.0; quietFrames = 0; voicedFrames = 0
                    writer = WavWriter(File(outDir, "seg_%05d_%d.part".format(index, segStart)), SAMPLE_RATE)
                }
                writer!!.write(buf, n)
                var frameSq = 0.0
                for (i in 0 until n) { val v = buf[i].toDouble(); frameSq += v * v }
                sumSquares += frameSq
                samplesInSeg += n
                val frameRms = sqrt(frameSq / n)
                onLevel((frameRms / 3000.0).coerceIn(0.0, 1.0).toFloat())
                quietFrames = if (frameRms < PAUSE_RMS) quietFrames + 1 else 0
                if (frameRms > VOICE_RMS) voicedFrames++

                val cut = when {
                    samplesInSeg >= hardMax -> true
                    samplesInSeg >= target && (!smartCut || quietFrames >= 3) -> true // 300 ms pause
                    else -> false
                }
                if (cut) closeSegment()
            }
        } catch (e: Exception) {
            Log.e(TAG, "recording error", e)
        } finally {
            try { record.stop() } catch (_: Exception) {}
            record.release()
            closeSegment()
            running = false
        }
    }

    /** Minimal streaming WAV writer: header is patched with the real sizes on close. */
    private class WavWriter(val file: File, private val rate: Int) {
        private val raf = RandomAccessFile(file, "rw").apply { setLength(0); write(ByteArray(44)) }
        private var dataBytes = 0L
        private val bytes = ByteArray(SAMPLE_RATE / 10 * 2)

        fun write(samples: ShortArray, n: Int) {
            for (i in 0 until n) {
                val s = samples[i].toInt()
                bytes[i * 2] = (s and 0xff).toByte()
                bytes[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
            }
            raf.write(bytes, 0, n * 2)
            dataBytes += n * 2
        }

        fun close() {
            raf.seek(0)
            raf.write(header())
            raf.close()
        }

        private fun header(): ByteArray {
            val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt((36 + dataBytes).toInt()); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
            h.putInt(rate); h.putInt(rate * 2); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(dataBytes.toInt())
            return h.array()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val PAUSE_RMS = 350.0
        private const val VOICE_RMS = 600.0
        /** Segments with less voiced audio than this are considered silent. */
        const val MIN_VOICED_MS = 700L
        private const val TAG = "SegmentRecorder"
    }
}
