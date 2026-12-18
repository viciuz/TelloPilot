package com.viciuz.tellopilot

/** One action in an automated flight sequence. */
sealed class Step {
    data class Cmd(val text: String) : Step()
    data class Wait(val ms: Long) : Step()
    object Photo : Step()
    object RecStart : Step()
    object RecStop : Step()
}

object Presets {
    fun turn360() = listOf<Step>(Step.Cmd("cw 360"))

    fun square() = (1..4).flatMap { listOf<Step>(Step.Cmd("forward 100"), Step.Cmd("cw 90")) }

    // Two half circles of 1 m radius; "curve" arcs through (x1,y1,z1) to (x2,y2,z2) in cm.
    fun circle() = listOf<Step>(
        Step.Cmd("curve 100 100 0 0 200 0 30"),
        Step.Cmd("curve -100 -100 0 0 -200 0 30")
    )

    fun dronie() = listOf<Step>(
        Step.RecStart,
        Step.Wait(500),
        Step.Cmd("go -250 0 120 50"),
        Step.Wait(800),
        Step.Cmd("go 250 0 -120 50"),
        Step.RecStop
    )

    fun panorama() = (1..8).flatMap {
        listOf<Step>(Step.Photo, Step.Wait(700), Step.Cmd("cw 45"), Step.Wait(500))
    }
}

/**
 * Runs a list of steps on a background thread. Stick streaming is paused for the duration
 * so it doesn't interrupt go/curve/cw commands.
 */
class SequenceRunner(
    private val client: () -> TelloClient?,
    private val takePhoto: () -> Unit,
    private val setRecording: (Boolean) -> Unit,
    private val onProgress: (String) -> Unit,
    private val onDone: (error: String?) -> Unit
) {
    @Volatile private var thread: Thread? = null
    @Volatile private var cancelled = false

    val running: Boolean get() = thread != null

    fun start(name: String, steps: List<Step>) {
        if (thread != null) return
        cancelled = false
        val t = Thread({ run(name, steps) }, "tello-sequence")
        thread = t
        t.start()
    }

    fun cancel() {
        if (thread == null) return
        cancelled = true
        client()?.send("stop")
        thread?.interrupt()
    }

    private fun run(name: String, steps: List<Step>) {
        var error: String? = null
        var startedRecording = false
        client()?.rcPaused = true
        try {
            for ((index, step) in steps.withIndex()) {
                if (cancelled) break
                onProgress("$name: step ${index + 1}/${steps.size}")
                when (step) {
                    is Step.Cmd -> {
                        val reply = client()?.sendAndAwait(step.text)
                        if (cancelled) break
                        if (reply == null) {
                            error = "No reply to '${step.text}'"
                            break
                        }
                        if (reply.startsWith("error")) {
                            error = "Drone refused '${step.text}': $reply"
                            break
                        }
                    }
                    is Step.Wait -> sleepUnlessCancelled(step.ms)
                    Step.Photo -> takePhoto()
                    Step.RecStart -> {
                        startedRecording = true
                        setRecording(true)
                    }
                    Step.RecStop -> {
                        startedRecording = false
                        setRecording(false)
                    }
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            if (startedRecording) setRecording(false)
            client()?.setSticks(0, 0, 0, 0)
            client()?.rcPaused = false
            thread = null
            onDone(if (cancelled) null else error)
        }
    }

    private fun sleepUnlessCancelled(ms: Long) {
        var left = ms
        while (left > 0 && !cancelled) {
            Thread.sleep(minOf(left, 100))
            left -= 100
        }
    }
}
