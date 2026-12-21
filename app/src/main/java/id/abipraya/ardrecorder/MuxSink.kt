package id.abipraya.ardrecorder

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * Satu MediaMuxer yang dipakai bersama oleh encoder video dan encoder suara.
 * Penulisan berjalan bertahap selama merekam (seperti MediaRecorder), bukan sekaligus di akhir.
 * Muxer dimulai setelah semua jalur (expectedTracks) terdaftar; sampel yang datang lebih dulu ditahan.
 */
class MuxSink(fd: FileDescriptor, private val expectedTracks: Int) {
    private class Pending(val track: Int, val data: ByteArray, val info: MediaCodec.BufferInfo)

    private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var added = 0
    private var started = false
    private var released = false
    private var videoSamples = 0
    private val pending = ArrayList<Pending>()

    @Synchronized
    fun addTrack(format: MediaFormat): Int {
        val t = muxer.addTrack(format)
        added++
        if (added >= expectedTracks) startNow()
        return t
    }

    private fun startNow() {
        if (started) return
        muxer.start()
        started = true
        for (p in pending) {
            try { muxer.writeSampleData(p.track, ByteBuffer.wrap(p.data), p.info) } catch (e: Exception) { Log.w(TAG, "tulis tertunda gagal", e) }
        }
        pending.clear()
    }

    @Synchronized
    fun write(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo, isVideo: Boolean) {
        if (released || info.size <= 0) return
        if (isVideo) videoSamples++
        if (!started) {
            val bytes = ByteArray(info.size)
            buf.position(info.offset)
            buf.get(bytes)
            val i = MediaCodec.BufferInfo().also { it.set(0, info.size, info.presentationTimeUs, info.flags) }
            pending.add(Pending(track, bytes, i))
            return
        }
        buf.position(info.offset)
        buf.limit(info.offset + info.size)
        try { muxer.writeSampleData(track, buf, info) } catch (e: Exception) { Log.w(TAG, "tulis sampel gagal", e) }
    }

    /** @return true jika file valid (ada sampel video dan muxer berhenti tanpa galat). */
    @Synchronized
    fun stop(): Boolean {
        if (released) return false
        released = true
        var ok = started && videoSamples > 0
        try { if (started) muxer.stop() } catch (e: Exception) { Log.e(TAG, "stop muxer gagal", e); ok = false }
        try { muxer.release() } catch (_: Exception) {}
        return ok
    }

    /** Batalkan tanpa menghasilkan file. */
    @Synchronized
    fun abort() {
        if (released) return
        released = true
        try { if (started) muxer.stop() } catch (_: Exception) {}
        try { muxer.release() } catch (_: Exception) {}
    }

    companion object { private const val TAG = "MuxSink" }
}
