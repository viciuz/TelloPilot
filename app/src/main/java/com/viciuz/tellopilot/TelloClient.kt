package com.viciuz.tellopilot

import android.net.Network
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class TelloState(
    val battery: Int,
    val height: Int,
    val tof: Int,
    val tempHigh: Int,
    val flightTime: Int,
    val pitch: Int,
    val roll: Int,
    val yaw: Int,
    val baro: Float
)

/**
 * Tello UDP protocol: commands on 192.168.10.1:8889, state on local 8890,
 * H.264 video on local 11111.
 */
class TelloClient(
    private val network: Network?,
    private val onResponse: (String) -> Unit,
    private val onState: (TelloState) -> Unit,
    private val onVideoFrame: (ByteArray) -> Unit
) {
    @Volatile private var running = false
    private val threads = mutableListOf<Thread>()
    private var cmdSocket: DatagramSocket? = null
    private var stateSocket: DatagramSocket? = null
    private var videoSocket: DatagramSocket? = null
    private val tello = InetAddress.getByName("192.168.10.1")

    @Volatile private var lastStateAt = 0L
    @Volatile private var lastVideoAt = 0L

    // Stick streaming must pause while a go/curve/cw command sequence runs, otherwise the
    // constant "rc" packets interrupt the command in progress.
    @Volatile var rcPaused = false

    private val responses = LinkedBlockingQueue<String>(32)
    private val seq = AtomicInteger(1)

    @Volatile private var roll = 0
    @Volatile private var pitch = 0
    @Volatile private var throttle = 0
    @Volatile private var yaw = 0

    fun setSticks(roll: Int, pitch: Int, throttle: Int, yaw: Int) {
        this.roll = roll
        this.pitch = pitch
        this.throttle = throttle
        this.yaw = yaw
    }

    fun start() {
        if (running) return
        running = true
        lastVideoAt = SystemClock.elapsedRealtime()
        cmdSocket = open(null)
        stateSocket = open(8890)
        videoSocket = open(11111)
        spawn("tello-cmd-rx", ::commandReceiver)
        spawn("tello-state-rx", ::stateReceiver)
        spawn("tello-video-rx", ::videoReceiver)
        spawn("tello-control", ::controlLoop)
    }

    fun stop() {
        running = false
        listOf(cmdSocket, stateSocket, videoSocket).forEach { it?.close() }
        threads.forEach { it.interrupt() }
        threads.clear()
    }

    fun send(command: String) {
        Thread {
            try {
                transmit(command)
            } catch (_: Exception) {
            }
        }.start()
    }

    /** Sends a binary packet (Throw & Go, diagonal flips) on the command port. */
    fun sendPacket(data: ByteArray) {
        Thread {
            try {
                cmdSocket?.send(DatagramPacket(data, data.size, tello, 8889))
            } catch (_: Exception) {
            }
        }.start()
    }

    fun throwAndGo() = sendPacket(TelloPacket.throwAndGo(nextSeq()))

    fun flipDiagonal(direction: Int) = sendPacket(TelloPacket.flip(direction, nextSeq()))

    private fun nextSeq() = seq.getAndIncrement() and 0xFFFF

    /** Sends a command and blocks until the drone answers (or the timeout passes). */
    fun sendAndAwait(command: String, timeoutMs: Long = 20_000): String? {
        responses.clear()
        return try {
            transmit(command)
            responses.poll(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun open(port: Int?): DatagramSocket {
        val socket = DatagramSocket(null)
        socket.reuseAddress = true
        network?.bindSocket(socket)
        socket.bind(if (port != null) InetSocketAddress(port) else InetSocketAddress(0))
        socket.soTimeout = 1000
        return socket
    }

    private fun spawn(name: String, body: () -> Unit) {
        threads += Thread(body, name).also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun transmit(command: String) {
        val data = command.toByteArray()
        cmdSocket?.send(DatagramPacket(data, data.size, tello, 8889))
    }

    private fun commandReceiver() {
        val buf = ByteArray(1024)
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                cmdSocket?.receive(packet) ?: return
                val d = packet.data
                if (packet.length >= 9 && d[0] == 0xCC.toByte()) {
                    // Binary reply to a binary command: report which message was acknowledged.
                    val id = (d[5].toInt() and 0xFF) or ((d[6].toInt() and 0xFF) shl 8)
                    onResponse("Drone acknowledged 0x%04x".format(id))
                    continue
                }
                val text = String(d, 0, packet.length).trim()
                responses.offer(text)
                onResponse(text)
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                if (running) Thread.sleep(100)
            }
        }
    }

    private fun stateReceiver() {
        val buf = ByteArray(1024)
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                stateSocket?.receive(packet) ?: return
                lastStateAt = SystemClock.elapsedRealtime()
                val fields = String(packet.data, 0, packet.length).trim()
                    .split(';')
                    .mapNotNull { f -> f.split(':').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
                    .toMap()
                onState(
                    TelloState(
                        battery = fields["bat"]?.toIntOrNull() ?: 0,
                        height = fields["h"]?.toIntOrNull() ?: 0,
                        tof = fields["tof"]?.toIntOrNull() ?: 0,
                        tempHigh = fields["temph"]?.toIntOrNull() ?: 0,
                        flightTime = fields["time"]?.toIntOrNull() ?: 0,
                        pitch = fields["pitch"]?.toIntOrNull() ?: 0,
                        roll = fields["roll"]?.toIntOrNull() ?: 0,
                        yaw = fields["yaw"]?.toIntOrNull() ?: 0,
                        baro = fields["baro"]?.toFloatOrNull() ?: 0f
                    )
                )
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                if (running) Thread.sleep(100)
            }
        }
    }

    // A frame ends on the first packet shorter than the 1460-byte payload size.
    private fun videoReceiver() {
        val buf = ByteArray(4096)
        val frame = ByteArrayOutputStream()
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                videoSocket?.receive(packet) ?: return
                lastVideoAt = SystemClock.elapsedRealtime()
                frame.write(packet.data, 0, packet.length)
                if (packet.length < 1460) {
                    onVideoFrame(frame.toByteArray())
                    frame.reset()
                } else if (frame.size() > 2_000_000) {
                    frame.reset()
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                if (running) Thread.sleep(100)
            }
        }
    }

    // Self-healing session: stick input is always streamed at 20 Hz (it doubles as the
    // keep-alive), "command" is repeated until telemetry arrives, and "streamon" is repeated
    // until video arrives. Nothing here depends on a one-off handshake succeeding.
    private fun controlLoop() {
        var lastCommand = 0L
        var lastStreamOn = 0L
        while (running) {
            try {
                val now = SystemClock.elapsedRealtime()
                val stateFresh = lastStateAt != 0L && now - lastStateAt < 3000
                if (!stateFresh && now - lastCommand > 1000) {
                    transmit("command")
                    lastCommand = now
                }
                if (stateFresh && now - lastVideoAt > 3000 && now - lastStreamOn > 3000) {
                    transmit("streamon")
                    lastStreamOn = now
                }
                if (!rcPaused) transmit("rc $roll $pitch $throttle $yaw")
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                return
            } catch (_: Exception) {
                if (running) Thread.sleep(200)
            }
        }
    }
}
