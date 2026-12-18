package com.viciuz.tellopilot

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.util.concurrent.LinkedBlockingQueue

/** Decodes the Tello H.264 Annex-B stream straight onto a Surface. */
class VideoDecoder(private val surface: Surface) {

    private val queue = LinkedBlockingQueue<ByteArray>(60)
    @Volatile private var running = true
    private val thread = Thread(::run, "tello-decoder")

    fun start() = thread.start()

    fun submit(frame: ByteArray) {
        if (!queue.offer(frame)) {
            queue.clear()
            queue.offer(frame)
        }
    }

    fun stop() {
        running = false
        thread.interrupt()
        thread.join(1000)
    }

    private fun run() {
        var codec: MediaCodec? = null
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 960, 720)
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, surface, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()

            while (running) {
                val frame = queue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (frame != null) {
                    val index = codec.dequeueInputBuffer(20_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        buffer.clear()
                        if (frame.size <= buffer.capacity()) {
                            buffer.put(frame)
                            codec.queueInputBuffer(index, 0, frame.size, System.nanoTime() / 1000, 0)
                        } else {
                            codec.queueInputBuffer(index, 0, 0, 0, 0)
                        }
                    }
                }
                while (true) {
                    val out = codec.dequeueOutputBuffer(info, 0)
                    if (out == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (out >= 0) codec.releaseOutputBuffer(out, true)
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            codec?.release()
        }
    }
}
