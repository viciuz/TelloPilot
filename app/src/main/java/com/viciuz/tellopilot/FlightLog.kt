package com.viciuz.tellopilot

import android.os.SystemClock
import java.io.File

/** Records stick input and commands with timestamps, and replays them later. */
class FlightLog(private val file: File) {

    private class Event(val t: Long, val command: String?, val sticks: IntArray?)

    private val events = ArrayList<Event>()
    private var startedAt = 0L
    @Volatile private var replayThread: Thread? = null

    @Volatile var recording = false
        private set

    val replaying: Boolean get() = replayThread != null
    val hasFlight: Boolean get() = file.exists() && file.length() > 0

    fun start() {
        synchronized(events) {
            events.clear()
            startedAt = SystemClock.elapsedRealtime()
            recording = true
        }
    }

    fun sticks(roll: Int, pitch: Int, throttle: Int, yaw: Int) {
        if (!recording) return
        synchronized(events) {
            events.add(Event(SystemClock.elapsedRealtime() - startedAt, null, intArrayOf(roll, pitch, throttle, yaw)))
        }
    }

    fun command(text: String) {
        if (!recording) return
        synchronized(events) {
            events.add(Event(SystemClock.elapsedRealtime() - startedAt, text, null))
        }
    }

    fun stop() {
        if (!recording) return
        recording = false
        synchronized(events) {
            events.add(Event(SystemClock.elapsedRealtime() - startedAt, null, intArrayOf(0, 0, 0, 0)))
            file.writeText(events.joinToString("\n") { e ->
                if (e.command != null) "${e.t}|C|${e.command}" else "${e.t}|S|${e.sticks!!.joinToString(",")}"
            })
        }
    }

    fun replay(client: TelloClient, onDone: () -> Unit) {
        if (replayThread != null || !hasFlight) return
        val saved = file.readLines().mapNotNull { line ->
            val p = line.split('|')
            if (p.size != 3) return@mapNotNull null
            val t = p[0].toLongOrNull() ?: return@mapNotNull null
            if (p[1] == "C") {
                Event(t, p[2], null)
            } else {
                val s = p[2].split(',').mapNotNull { it.toIntOrNull() }
                if (s.size == 4) Event(t, null, s.toIntArray()) else null
            }
        }
        val t = Thread({
            val base = SystemClock.elapsedRealtime()
            try {
                for (e in saved) {
                    val wait = e.t - (SystemClock.elapsedRealtime() - base)
                    if (wait > 0) Thread.sleep(wait)
                    if (e.command != null) {
                        client.send(e.command)
                    } else {
                        val s = e.sticks!!
                        client.setSticks(s[0], s[1], s[2], s[3])
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                client.setSticks(0, 0, 0, 0)
                replayThread = null
                onDone()
            }
        }, "tello-replay")
        replayThread = t
        t.start()
    }

    fun cancelReplay() {
        replayThread?.interrupt()
    }
}
