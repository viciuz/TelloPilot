package com.viciuz.tellopilot

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.nio.ByteBuffer

/**
 * Writes the raw Tello H.264 access units into an MP4 without re-encoding.
 * Recording begins at the first keyframe once SPS and PPS have been seen.
 */
class Mp4Recorder(
    private val pfd: ParcelFileDescriptor,
    private val onClosed: (hadVideo: Boolean) -> Unit
) {
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var startUs = 0L
    private var closed = false

    @Synchronized
    fun onFrame(frame: ByteArray) {
        if (closed) return
        var hasSlice = false
        var keyframe = false
        for (nal in splitNals(frame)) {
            when (nal[0].toInt() and 0x1F) {
                7 -> sps = nal
                8 -> pps = nal
                5 -> {
                    hasSlice = true
                    keyframe = true
                }
                1 -> hasSlice = true
            }
        }
        if (!hasSlice) return

        val nowUs = SystemClock.elapsedRealtimeNanos() / 1000
        if (muxer == null) {
            val s = sps
            val p = pps
            if (!keyframe || s == null || p == null) return
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 960, 720)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(START_CODE + s))
            format.setByteBuffer("csd-1", ByteBuffer.wrap(START_CODE + p))
            val m = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            track = m.addTrack(format)
            m.start()
            muxer = m
            startUs = nowUs
        }
        val info = MediaCodec.BufferInfo()
        info.set(0, frame.size, nowUs - startUs, if (keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        try {
            muxer?.writeSampleData(track, ByteBuffer.wrap(frame), info)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun stop() {
        if (closed) return
        closed = true
        val hadVideo = muxer != null
        try {
            muxer?.stop()
        } catch (_: Exception) {
        }
        try {
            muxer?.release()
        } catch (_: Exception) {
        }
        try {
            pfd.close()
        } catch (_: Exception) {
        }
        onClosed(hadVideo)
    }

    private fun splitNals(d: ByteArray): List<ByteArray> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 2 < d.size) {
            if (d[i] == 0.toByte() && d[i + 1] == 0.toByte() && d[i + 2] == 1.toByte()) {
                starts.add(i + 3)
                i += 3
            } else {
                i++
            }
        }
        val out = ArrayList<ByteArray>()
        for (k in starts.indices) {
            var end = if (k + 1 < starts.size) starts[k + 1] - 3 else d.size
            while (k + 1 < starts.size && end > starts[k] && d[end - 1] == 0.toByte()) end--
            if (end > starts[k]) out.add(d.copyOfRange(starts[k], end))
        }
        return out
    }

    private companion object {
        val START_CODE = byteArrayOf(0, 0, 0, 1)
    }
}
