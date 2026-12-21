package id.abipraya.ardrecorder

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.util.Log
import java.io.File

/**
 * Merekam suara INTERNAL perangkat (suara game/aplikasi langsung dari sistem, bukan dari speaker)
 * memakai AudioPlaybackCapture (Android 10+). Opsional dicampur dengan mikrofon.
 * Hasil: file M4A (AAC stereo) yang nanti digabung ke video.
 *
 * Keterbatasan Android: aplikasi/game yang melarang perekaman audio, serta suara panggilan
 * (VoIP/telepon), tidak bisa diambil.
 */
class InternalAudioRecorder(
    private val projection: MediaProjection,
    private val mixMic: Boolean,
    val file: File
) {
    companion object {
        private const val RATE = 44_100
        private const val TAG = "InternalAudio"
    }

    @Volatile private var running = false
    private var rec: AudioRecord? = null
    private var mic: AudioRecord? = null
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var muxerStarted = false
    private var thread: Thread? = null
    private var totalFrames = 0L
    @Volatile var micMixed = false
        private set

    @SuppressLint("MissingPermission")
    fun start() {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder()
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(minBuf * 2, 32_768))
            .setAudioPlaybackCaptureConfig(cfg)
            .build()
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); throw IllegalStateException("Suara internal tidak bisa dibuka") }
        rec = r

        if (mixMic) {
            try {
                val mb = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val m = AudioRecord(
                    MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(mb * 2, 16_384)
                )
                if (m.state == AudioRecord.STATE_INITIALIZED) { mic = m; micMixed = true } else m.release()
            } catch (e: Exception) { Log.w(TAG, "Mikrofon tidak bisa dicampur", e) }
        }

        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        codec = c
        muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        running = true
        mic?.startRecording()
        r.startRecording()
        thread = Thread({ loop(r) }, "ard-internal-audio").also { it.start() }
    }

    private fun loop(r: AudioRecord) {
        val buf = ByteArray(4096)           // 1024 frame stereo
        val micBuf = ByteArray(2048)        // 1024 sampel mono
        try {
            while (running) {
                val n = r.read(buf, 0, buf.size)
                if (n < 0) break
                if (n == 0) continue
                val m = mic
                if (m != null) {
                    val mn = m.read(micBuf, 0, minOf(n / 2, micBuf.size), AudioRecord.READ_NON_BLOCKING)
                    if (mn > 0) mix(buf, n, micBuf, mn)
                }
                feed(buf, n)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Perekaman suara internal terhenti", e)
        }
    }

    /** Campur sampel mikrofon (mono) ke kiri dan kanan, dengan pembatasan agar tidak pecah. */
    private fun mix(buf: ByteArray, n: Int, mic: ByteArray, mn: Int) {
        val frames = minOf(n / 4, mn / 2)
        for (i in 0 until frames) {
            val ms = ((mic[i * 2 + 1].toInt() shl 8) or (mic[i * 2].toInt() and 0xFF)).toShort().toInt()
            for (ch in 0..1) {
                val idx = i * 4 + ch * 2
                val s = ((buf[idx + 1].toInt() shl 8) or (buf[idx].toInt() and 0xFF)).toShort().toInt()
                val v = (s + ms).coerceIn(-32768, 32767)
                buf[idx] = (v and 0xFF).toByte()
                buf[idx + 1] = ((v shr 8) and 0xFF).toByte()
            }
        }
    }

    private fun feed(buf: ByteArray, n: Int) {
        val c = codec ?: return
        var off = 0
        while (off < n) {
            val idx = c.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val ib = c.getInputBuffer(idx) ?: continue
                ib.clear()
                val len = minOf(ib.remaining(), n - off)
                ib.put(buf, off, len)
                c.queueInputBuffer(idx, 0, len, totalFrames * 1_000_000L / RATE, 0)
                totalFrames += len / 4
                off += len
            }
            drain(false)
        }
    }

    private fun drain(untilEos: Boolean) {
        val c = codec ?: return
        val m = muxer ?: return
        val info = MediaCodec.BufferInfo()
        var idle = 0
        while (true) {
            val idx = c.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!untilEos || ++idle > 100) return }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) { track = m.addTrack(c.outputFormat); m.start(); muxerStarted = true }
                }
                idx >= 0 -> {
                    val ob = c.getOutputBuffer(idx)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (ob != null && info.size > 0 && muxerStarted) {
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        m.writeSampleData(track, ob, info)
                    }
                    c.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /** Hentikan dan tutup file. true bila file audio valid. */
    fun stop(): Boolean {
        running = false
        try { thread?.join(2000) } catch (_: Exception) {}
        try { rec?.stop() } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        try { mic?.stop() } catch (_: Exception) {}
        try { mic?.release() } catch (_: Exception) {}
        rec = null; mic = null
        try {
            val c = codec
            if (c != null) {
                var queued = false
                var tries = 0
                while (!queued && tries++ < 20) {
                    val idx = c.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        c.queueInputBuffer(idx, 0, 0, totalFrames * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        queued = true
                    }
                }
                drain(true)
            }
        } catch (e: Exception) { Log.w(TAG, "Gagal menutup encoder", e) }
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        var ok = muxerStarted
        try { if (muxerStarted) muxer?.stop() } catch (e: Exception) { ok = false }
        try { muxer?.release() } catch (_: Exception) {}
        muxer = null
        return ok
    }
}
