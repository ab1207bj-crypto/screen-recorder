package id.abipraya.ardrecorder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import android.view.Surface

/** Encoder H.264 dari Surface layar; hasilnya langsung dikirim ke MuxSink. */
class ScreenVideoEncoder(
    private val w: Int,
    private val h: Int,
    private val bitrate: Int,
    private val sink: MuxSink,
    private val t0Nanos: Long
) {
    private var codec: MediaCodec? = null
    private var thread: Thread? = null
    private var track = -1
    private var firstCodecPts = -1L
    private var firstArrivalUs = 0L
    private var lastPts = -1L

    fun start(): Surface {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val s = c.createInputSurface()
        c.start()
        codec = c
        thread = Thread({ loop(c) }, "ard-video-enc").also { it.start() }
        return s
    }

    private fun loop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val idx = c.dequeueOutputBuffer(info, 10_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> track = sink.addTrack(c.outputFormat)
                    idx >= 0 -> {
                        val buf = c.getOutputBuffer(idx)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buf != null && info.size > 0 && !config && track >= 0) {
                            if (firstCodecPts < 0) {
                                firstCodecPts = info.presentationTimeUs
                                firstArrivalUs = (System.nanoTime() - t0Nanos) / 1000
                            }
                            var pts = info.presentationTimeUs - firstCodecPts + firstArrivalUs
                            if (pts <= lastPts) pts = lastPts + 1
                            lastPts = pts
                            info.presentationTimeUs = pts
                            sink.write(track, buf, info, true)
                        }
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        c.releaseOutputBuffer(idx, false)
                        if (eos) break
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("ScreenVideoEnc", "Encoder video terhenti", e)
        }
    }

    /** Akhiri stream dan tunggu semua frame tertulis. */
    fun stop() {
        try { codec?.signalEndOfInputStream() } catch (_: Exception) {}
        try { thread?.join(5000) } catch (_: Exception) {}
        release()
    }

    fun release() {
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
    }
}
