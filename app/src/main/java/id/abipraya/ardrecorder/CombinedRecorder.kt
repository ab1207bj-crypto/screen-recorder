package id.abipraya.ardrecorder

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.FileDescriptor
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Satu mikrofon untuk dua tujuan sekaligus:
 *  1. Direkam ke file M4A (AAC) lewat MediaCodec + MediaMuxer.
 *  2. Dialirkan (PCM 16 kHz mono) lewat pipa ke SpeechRecognizer (EXTRA_AUDIO_SOURCE, Android 13+),
 *     sehingga pengenal suara tidak perlu membuka mikrofon sendiri (yang bentrok di Android).
 */
class CombinedRecorder(private val outFd: FileDescriptor) {

    companion object {
        const val RATE = 16_000
        private const val TAG = "CombinedRecorder"
    }

    @Volatile var paused = false
    @Volatile var peak = 0
        private set
    @Volatile private var loud = false
    @Volatile private var running = false

    private var record: AudioRecord? = null
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var muxerStarted = false
    private var captureThread: Thread? = null
    private var writerThread: Thread? = null
    private var totalSamples = 0L
    @Volatile private var failed = false

    private val queue = ArrayBlockingQueue<ByteArray>(120)
    /** Rekaman ~0,6 detik terakhir: diputar ulang di awal sesi pengenalan baru agar kata pertama tidak hilang. */
    private val preroll = java.util.ArrayDeque<ByteArray>()
    private val prerollMax = 5
    private val lock = Any()
    private var sink: OutputStream? = null
    private var recogSrc: ParcelFileDescriptor? = null

    @Suppress("MissingPermission")
    fun start() {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 2, 16_384)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("Mikrofon tidak bisa dibuka")
        }
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        codec = c
        muxer = MediaMuxer(outFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        record = rec
        running = true
        rec.startRecording()

        writerThread = Thread({ writerLoop() }, "ard-pipe-writer").also { it.start() }
        captureThread = Thread({ captureLoop(rec) }, "ard-capture").also { it.start() }
    }

    // ---------- Pipa untuk SpeechRecognizer ----------

    /** Buat pipa baru; ujung baca diberikan ke pengenal suara. Panggil closeRecognizerSource() setelah selesai. */
    fun openRecognizerSource(): ParcelFileDescriptor {
        closeRecognizerSource()
        val pipe = ParcelFileDescriptor.createPipe()
        synchronized(lock) {
            queue.clear()
            preroll.forEach { queue.offer(it) }
            sink = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
            recogSrc = pipe[0]
        }
        return pipe[0]
    }

    fun closeRecognizerSource() {
        val s: OutputStream?
        val r: ParcelFileDescriptor?
        synchronized(lock) { s = sink; sink = null; r = recogSrc; recogSrc = null }
        try { s?.close() } catch (_: Exception) {}
        try { r?.close() } catch (_: Exception) {}
    }

    /** Apakah ada suara cukup keras sejak terakhir dicek (untuk mendeteksi pengenal yang tidak menerima pipa). */
    fun consumeLoud(): Boolean { val v = loud; loud = false; return v }

    // ---------- Thread ----------

    private fun writerLoop() {
        while (running) {
            val chunk = try { queue.poll(200, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null }
            if (chunk == null) continue
            val s = synchronized(lock) { sink } ?: continue
            try {
                s.write(chunk)
                s.flush()
            } catch (e: IOException) {
                synchronized(lock) { if (sink === s) sink = null }
                try { s.close() } catch (_: Exception) {}
            }
        }
    }

    private fun captureLoop(rec: AudioRecord) {
        val buf = ByteArray(4096)
        try {
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) { failed = true; break }
                if (n == 0) continue
                var p = 0
                var i = 0
                while (i + 1 < n) {
                    val v = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt()
                    val a = if (v < 0) -v else v
                    if (a > p) p = a
                    i += 2
                }
                peak = p
                if (p > 3000 && !paused) loud = true
                if (paused) continue
                encode(buf, n)
                val copy = buf.copyOf(n)
                synchronized(lock) {
                    if (sink != null) queue.offer(copy)
                    else { preroll.addLast(copy); while (preroll.size > prerollMax) preroll.removeFirst() }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Perekaman terhenti", e)
            failed = true
        }
    }

    private fun encode(buf: ByteArray, n: Int) {
        val c = codec ?: return
        var off = 0
        while (off < n) {
            val idx = c.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val ib = c.getInputBuffer(idx) ?: continue
                ib.clear()
                val len = minOf(ib.remaining(), n - off)
                ib.put(buf, off, len)
                c.queueInputBuffer(idx, 0, len, totalSamples * 1_000_000L / RATE, 0)
                totalSamples += len / 2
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
                    if (!muxerStarted) {
                        track = m.addTrack(c.outputFormat)
                        m.start()
                        muxerStarted = true
                    }
                }
                idx >= 0 -> {
                    val ob = c.getOutputBuffer(idx)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (ob != null && info.size > 0 && muxerStarted) {
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        m.writeSampleData(track, ob, info)
                    }
                    c.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /** Hentikan dan tutup file. Mengembalikan true bila file audio valid. */
    fun stop(): Boolean {
        running = false
        closeRecognizerSource()
        try { captureThread?.join(2000) } catch (_: Exception) {}
        try { writerThread?.join(500) } catch (_: Exception) {}
        try { record?.stop() } catch (_: Exception) {}
        try { record?.release() } catch (_: Exception) {}
        record = null
        var ok = !failed || muxerStarted
        try {
            val c = codec
            if (c != null) {
                var queued = false
                var tries = 0
                while (!queued && tries++ < 20) {
                    val idx = c.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        c.queueInputBuffer(idx, 0, 0, totalSamples * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        queued = true
                    }
                }
                drain(true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal menutup encoder", e); ok = ok && muxerStarted
        }
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        try { if (muxerStarted) muxer?.stop() else ok = false } catch (e: Exception) { ok = false; Log.w(TAG, "muxer.stop gagal", e) }
        try { muxer?.release() } catch (_: Exception) {}
        muxer = null
        return ok && muxerStarted
    }
}
