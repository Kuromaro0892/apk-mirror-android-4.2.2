package com.example.mirrorapk

import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Escucha en el puerto 7777, recibe video H.264 y audio de la PC,
 * decodifica el video sobre una Surface y envia los toques a la PC.
 */
class StreamServer(private val cb: Callbacks) {

    private companion object { const val TAG = "ScreenBridge" }

    interface Callbacks {
        fun onVideoSize(w: Int, h: Int)            // hilo de red
        fun onClientChanged(connected: Boolean)    // hilo de red
        fun onStatus(text: String) {}              // mensajes de diagnostico
        fun onFirstFrame() {}                      // ya se dibujo video en la pantalla
    }

    @Volatile private var stopped = false
    @Volatile var allowWifi = true           // false = solo conexiones por cable (adb/localhost)
    private var server: ServerSocket? = null
    private var discovery: DatagramSocket? = null
    @Volatile private var client: Socket? = null
    @Volatile private var out: OutputStream? = null
    private val sendLock = Any()
    private val sender = Executors.newSingleThreadExecutor()

    // Estado del decodificador (protegido por `lock`)
    private val lock = Any()
    private var surface: Surface? = null
    private var config: ByteArray? = null
    private var vw = 0
    private var vh = 0
    @Volatile private var decoder: MediaCodec? = null
    private var waitKey = true

    private val audioQueue = ArrayBlockingQueue<ByteArray>(64)

    fun start() {
        thread(name = "sb-accept", isDaemon = true) { acceptLoop() }
        thread(name = "sb-audio", isDaemon = true) { audioLoop() }
        thread(name = "sb-discovery", isDaemon = true) { discoveryLoop() }
    }

    fun stop() {
        stopped = true
        try { server?.close() } catch (_: IOException) {}
        try { discovery?.close() } catch (_: Exception) {}
        closeClient()
        sender.shutdownNow()
    }

    fun disconnectClient() = closeClient()

    fun setSurface(s: Surface?) {
        synchronized(lock) {
            surface = s
            if (s == null) stopDecoderLocked() else ensureDecoderLocked()
        }
    }

    /** action: 0 down, 1 move, 2 up. x e y normalizados 0..1. */
    fun sendTouch(action: Int, x: Float, y: Float) {
        val msg = ByteBuffer.allocate(5 + 9)
            .put(Protocol.T_TOUCH.toByte()).putInt(9)
            .put(action.toByte()).putFloat(x).putFloat(y).array()
        try {
            sender.execute {
                val o = out ?: return@execute
                try {
                    synchronized(sendLock) { o.write(msg); o.flush() }
                } catch (_: IOException) {
                    closeClient()
                }
            }
        } catch (_: Exception) {}
    }

    // ---------------- red ----------------

    private fun acceptLoop() {
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(Protocol.PORT))
            server = ss
            Log.i(TAG, "escuchando en el puerto ${Protocol.PORT}")
            cb.onStatus("Servidor listo (puerto ${Protocol.PORT})")
            while (!stopped) {
                val s = ss.accept()
                if (!allowWifi && !s.inetAddress.isLoopbackAddress) {   // Wi-Fi desactivado en ajustes
                    try { s.close() } catch (_: IOException) {}
                    continue
                }
                Log.i(TAG, "cliente conectado: ${s.inetAddress}")
                closeClient()                       // un solo cliente a la vez
                s.tcpNoDelay = true
                client = s
                out = s.getOutputStream()
                cb.onStatus("PC conectada (${s.inetAddress.hostAddress}), esperando video...")
                cb.onClientChanged(true)
                thread(name = "sb-reader", isDaemon = true) { serve(s) }
            }
        } catch (e: Exception) {
            if (!stopped) {
                Log.e(TAG, "error del servidor", e)
                cb.onStatus("ERROR del servidor: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun closeClient() {
        val s = client
        client = null
        out = null
        if (s != null) {
            try { s.close() } catch (_: IOException) {}
            synchronized(lock) {
                stopDecoderLocked()
                config = null
                waitKey = true
            }
            cb.onClientChanged(false)
        }
    }

    private fun serve(s: Socket) {
        try {
            val input = DataInputStream(s.getInputStream().buffered(256 * 1024))
            while (!stopped && client === s) {
                val type = input.readUnsignedByte()
                val len = input.readInt()
                if (len < 0 || len > Protocol.MAX_PAYLOAD) break
                val p = ByteArray(len)
                input.readFully(p)
                when (type) {
                    Protocol.T_HELLO -> if (len >= 4) {
                        val bb = ByteBuffer.wrap(p)
                        val w = bb.short.toInt() and 0xFFFF
                        val h = bb.short.toInt() and 0xFFFF
                        synchronized(lock) { vw = w; vh = h }
                        cb.onVideoSize(w, h)
                    }
                    Protocol.T_CONFIG -> synchronized(lock) {
                        config = p
                        ensureDecoderLocked()
                    }
                    Protocol.T_VIDEO -> if (len > 1) onVideo(p)
                    Protocol.T_AUDIO -> if (!audioQueue.offer(p)) {
                        audioQueue.poll()          // baja latencia: descartar lo mas viejo
                        audioQueue.offer(p)
                    }
                }
            }
        } catch (_: IOException) {
        } finally {
            if (client === s) closeClient()
        }
    }

    /** La PC manda "SB_DISCOVER" por broadcast UDP y el telefono responde "SB_HERE". */
    private fun discoveryLoop() {
        try {
            val ds = DatagramSocket(null)
            ds.reuseAddress = true
            ds.bind(InetSocketAddress(Protocol.DISCOVERY_PORT))
            discovery = ds
            val buf = ByteArray(64)
            while (!stopped) {
                val pkt = DatagramPacket(buf, buf.size)
                ds.receive(pkt)
                if (allowWifi && String(pkt.data, 0, pkt.length) == "SB_DISCOVER") {
                    val reply = "SB_HERE".toByteArray()
                    ds.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                }
            }
        } catch (_: Exception) {
            // cerrado al salir
        }
    }

    // ---------------- video ----------------

    private fun onVideo(p: ByteArray) {
        val key = (p[0].toInt() and 1) != 0
        synchronized(lock) {
            if (decoder == null) ensureDecoderLocked()
            val d = decoder ?: return
            if (waitKey && !key) return
            try {
                val idx = d.dequeueInputBuffer(5_000)
                if (idx < 0) { waitKey = true; return }   // decodificador saturado: esperar keyframe
                val buf = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    d.getInputBuffer(idx)
                } else {
                    @Suppress("DEPRECATION")
                    d.inputBuffers[idx]
                } ?: return
                buf.clear()
                buf.put(p, 1, p.size - 1)
                d.queueInputBuffer(idx, 0, p.size - 1, System.nanoTime() / 1000, 0)
                waitKey = false
            } catch (e: Exception) {
                stopDecoderLocked()
            }
        }
    }

    private fun ensureDecoderLocked() {
        if (decoder != null) return
        val s = surface
        val cfg = config
        if (s == null || !s.isValid || cfg == null || vw <= 0 || vh <= 0) return
        try {
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, vw, vh)
            val (sps, pps) = splitConfig(cfg)
            if (sps != null && pps != null) {
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                fmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            } else {
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(cfg))
            }
            if (Build.VERSION.SDK_INT >= 30) fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            c.configure(fmt, s, null, 0)
            c.start()
            decoder = c
            waitKey = true
            thread(name = "sb-decoder-out", isDaemon = true) { outputLoop(c) }
        } catch (e: Exception) {
            Log.e(TAG, "no se pudo iniciar el decodificador", e)
            cb.onStatus("ERROR de decodificador: ${e.javaClass.simpleName}: ${e.message}")
            decoder = null
        }
    }

    private fun stopDecoderLocked() {
        val d = decoder ?: return
        decoder = null
        try { d.stop() } catch (_: Exception) {}
        try { d.release() } catch (_: Exception) {}
    }

    private fun outputLoop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var first = true
        try {
            while (!stopped && decoder === c) {
                val i = c.dequeueOutputBuffer(info, 10_000)
                if (i >= 0) {
                    c.releaseOutputBuffer(i, true)           // true = dibujar en la Surface
                    if (first) { first = false; cb.onFirstFrame() }
                }
            }
        } catch (_: Exception) {
            // el decodificador se detuvo
        }
    }

    /** Separa SPS (NAL tipo 7) y PPS (tipo 8) de un bloque Annex-B; cada uno conserva su start code. */
    private fun splitConfig(d: ByteArray): Pair<ByteArray?, ByteArray?> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 3 <= d.size) {
            if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) {
                starts.add(i); i += 3
            } else i++
        }
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for ((k, st) in starts.withIndex()) {
            var end = if (k + 1 < starts.size) starts[k + 1] else d.size
            while (end > st + 3 && d[end - 1].toInt() == 0) end--
            if (st + 3 >= end) continue
            val type = d[st + 3].toInt() and 0x1F
            val nal = byteArrayOf(0, 0, 0, 1) + d.copyOfRange(st + 3, end)
            if (type == 7) sps = nal else if (type == 8) pps = nal
        }
        return Pair(sps, pps)
    }

    // ---------------- audio de la PC ----------------

    private fun audioLoop() {
        val ch = AudioFormat.CHANNEL_OUT_STEREO
        val enc = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(Protocol.AUDIO_RATE, ch, enc)
        val track = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder().setSampleRate(Protocol.AUDIO_RATE)
                            .setChannelMask(ch).setEncoding(enc).build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                AudioTrack(
                    android.media.AudioManager.STREAM_MUSIC,
                    Protocol.AUDIO_RATE,
                    ch,
                    enc,
                    minBuf * 2,
                    AudioTrack.MODE_STREAM
                )
            }
        } catch (_: Exception) { return }
        track.play()
        try {
            while (!stopped) {
                val chunk = audioQueue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                track.write(chunk, 0, chunk.size)
            }
        } catch (_: Exception) {
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
        }
    }
}
