package id.abipraya.ardrecorder

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer

/** Menggabung file video (tanpa suara) dengan file audio M4A menjadi satu MP4, tanpa encode ulang. */
object AvMuxer {
    private const val TAG = "AvMuxer"

    private fun firstTrack(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(prefix)) return i
        }
        return -1
    }

    /** @param audio boleh null/tidak ada: hasil = video saja. */
    fun mux(video: File, audio: File?, out: File, onProgress: ((Int) -> Unit)? = null): Boolean {
        val vEx = MediaExtractor()
        var aEx: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var started = false
        var ok = false
        var vCount = 0
        try {
            vEx.setDataSource(video.absolutePath)
            val vi = firstTrack(vEx, "video/")
            if (vi < 0) return false
            vEx.selectTrack(vi)
            var ai = -1
            if (audio != null && audio.exists() && audio.length() > 0) {
                aEx = MediaExtractor().also { it.setDataSource(audio.absolutePath) }
                ai = firstTrack(aEx, "audio/")
                if (ai >= 0) aEx.selectTrack(ai) else { aEx.release(); aEx = null }
            }
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vt = muxer.addTrack(vEx.getTrackFormat(vi))
            val at = if (aEx != null) muxer.addTrack(aEx.getTrackFormat(ai)) else -1
            muxer.start(); started = true

            val durUs = try { vEx.getTrackFormat(vi).getLong(MediaFormat.KEY_DURATION) } catch (_: Exception) { 0L }
            var lastPct = -1
            val buf = ByteBuffer.allocateDirect(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var vDone = false
            var aDone = aEx == null
            while (!vDone || !aDone) {
                val vTime = if (vDone) Long.MAX_VALUE else vEx.sampleTime.let { if (it < 0) Long.MAX_VALUE else it }
                val aTime = if (aDone) Long.MAX_VALUE else aEx!!.sampleTime.let { if (it < 0) Long.MAX_VALUE else it }
                if (vTime == Long.MAX_VALUE) vDone = true
                if (aTime == Long.MAX_VALUE) aDone = true
                if (vDone && aDone) break
                val useVideo = !vDone && (aDone || vTime <= aTime)
                val ex = if (useVideo) vEx else aEx!!
                buf.clear()
                val size = ex.readSampleData(buf, 0)
                if (size < 0) { if (useVideo) vDone = true else aDone = true; continue }
                buf.limit(size); buf.position(0)
                info.set(0, size, ex.sampleTime,
                    if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(if (useVideo) vt else at, buf, info)
                if (useVideo) vCount++
                if (durUs > 0 && onProgress != null) {
                    val pct = (info.presentationTimeUs * 100 / durUs).toInt().coerceIn(0, 99)
                    if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                }
                ex.advance()
            }
            ok = vCount > 0
        } catch (e: Exception) {
            Log.e(TAG, "Gagal menggabung audio dan video", e)
            ok = false
        } finally {
            try { if (started) muxer?.stop() } catch (e: Exception) { Log.e(TAG, "stop muxer gagal", e); ok = false }
            try { muxer?.release() } catch (_: Exception) {}
            try { vEx.release() } catch (_: Exception) {}
            try { aEx?.release() } catch (_: Exception) {}
        }
        if (ok) ok = verify(out)
        return ok
    }

    /**
     * Periksa sampel video: 4 byte pertama (panjang NAL) harus masuk akal.
     * @return jumlah sampel rusak, atau -1 jika file tidak bisa dibaca.
     */
    fun badVideoSamples(f: File): Int {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(f.absolutePath)
            val vi = firstTrack(ex, "video/")
            if (vi < 0) return -1
            ex.selectTrack(vi)
            val buf = ByteBuffer.allocateDirect(8 * 1024 * 1024)
            var bad = 0
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                if (n >= 4) {
                    val len = buf.getInt(0)
                    if (len <= 0 || len > n - 4) bad++
                }
                ex.advance()
            }
            bad
        } catch (e: Exception) { Log.e(TAG, "Cek sampel gagal", e); -1 } finally { ex.release() }
    }

    /** Pastikan file hasil bisa dibaca ulang dan punya jalur video. */
    private fun verify(f: File): Boolean {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(f.absolutePath)
            firstTrack(ex, "video/") >= 0 && f.length() > 1024
        } catch (e: Exception) { Log.e(TAG, "Verifikasi gagal", e); false } finally { ex.release() }
    }
}
