package com.example.mirrorapk

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import android.view.SurfaceHolder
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
 * Escucha en el puerto 7777, recibe el video (tiles comprimidos con LZ4) y el audio de la PC,
 * dibuja el video en la pantalla y envia los toques y el lapiz a la PC.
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

    // Estado del video (protegido por `lock`)
    private val lock = Any()
    private var holder: SurfaceHolder? = null
    private var assembler: FrameAssembler? = null
    private var bitmap: Bitmap? = null
    private var fbBuffer: ByteBuffer? = null
    private var dirty = false
    @Volatile private var firstDrawn = false
    private val renderSignal = ArrayBlockingQueue<Any>(1)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = Rect()
    private var frameBuf = ByteArray(256 * 1024)     // buffer reutilizable para los mensajes de video

    private val audioQueue = ArrayBlockingQueue<ByteArray>(64)

    fun start() {
        thread(name = "sb-accept", isDaemon = true) { acceptLoop() }
        thread(name = "sb-audio", isDaemon = true) { audioLoop() }
        thread(name = "sb-discovery", isDaemon = true) { discoveryLoop() }
        thread(name = "sb-render", isDaemon = true) { renderLoop() }
    }

    fun stop() {
        stopped = true
        try { server?.close() } catch (_: IOException) {}
        try { discovery?.close() } catch (_: Exception) {}
        closeClient()
        sender.shutdownNow()
    }

    fun disconnectClient() = closeClient()

    /** La pantalla (SurfaceView) esta lista o dejo de estarlo. */
    fun setHolder(h: SurfaceHolder?) {
        synchronized(lock) {
            holder = h
            dirty = true                        // volver a dibujar el ultimo cuadro en la superficie nueva
        }
        signalRender()
    }

    private fun signalRender() { renderSignal.offer(this) }

    /** action: 0 down, 1 move, 2 up. x e y normalizados 0..1. */
    fun sendTouch(action: Int, x: Float, y: Float) {
        val msg = ByteBuffer.allocate(5 + 9)
            .put(Protocol.T_TOUCH.toByte()).putInt(9)
            .put(action.toByte()).putFloat(x).putFloat(y).array()
        enqueue(msg)
    }

    /** Lapiz: action 0 down, 1 move, 2 up, 3 hover, 4 salio del rango. Presion 0..1, inclinacion en grados. */
    fun sendPen(action: Int, flags: Int, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float) {
        val msg = ByteBuffer.allocate(5 + 22)
            .put(Protocol.T_PEN.toByte()).putInt(22)
            .put(action.toByte()).put(flags.toByte())
            .putFloat(x).putFloat(y).putFloat(pressure).putFloat(tiltX).putFloat(tiltY).array()
        enqueue(msg)
    }

    private fun enqueue(msg: ByteArray) {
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
                assembler = null
                bitmap = null
                fbBuffer = null
                dirty = false
            }
            firstDrawn = false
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
                if (type == Protocol.T_FRAME) {              // camino rapido: sin crear un arreglo por mensaje
                    if (frameBuf.size < len) frameBuf = ByteArray(len)
                    input.readFully(frameBuf, 0, len)
                    if (!onFrame(frameBuf, len)) break
                    continue
                }
                val p = ByteArray(len)
                input.readFully(p)
                when (type) {
                    Protocol.T_HELLO -> if (len >= 4) {
                        val bb = ByteBuffer.wrap(p)
                        val w = bb.short.toInt() and 0xFFFF
                        val h = bb.short.toInt() and 0xFFFF
                        val pix = if (len >= 6) bb.get().toInt() and 0xFF else Protocol.PIX_RGB565
                        val tile = if (len >= 6) bb.get().toInt() and 0xFF else 64
                        if (!onHello(w, h, pix, tile)) break
                    }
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

    /** La PC anuncia el tamano y el formato del video. false = no se puede mostrar, cerrar. */
    private fun onHello(w: Int, h: Int, pix: Int, tile: Int): Boolean {
        val bpp = if (pix == Protocol.PIX_RGBA8888) 4 else 2
        try {
            val a = FrameAssembler(w, h, bpp, tile)
            val bmp = Bitmap.createBitmap(w, h, if (bpp == 4) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565)
            bmp.setHasAlpha(false)                           // los pixeles de la PC son opacos
            synchronized(lock) {
                assembler = a
                bitmap = bmp
                fbBuffer = ByteBuffer.wrap(a.fb)
                dirty = false
            }
        } catch (e: Throwable) {                             // incluye falta de memoria
            Log.e(TAG, "no se pudo preparar el video ${w}x$h", e)
            cb.onStatus("ERROR: no se pudo preparar el video ${w}x$h (${e.javaClass.simpleName}). " +
                "Baja la resolucion o usa color de 16 bits en la PC.")
            return false
        }
        cb.onVideoSize(w, h)
        return true
    }

    /** Un mensaje de video (tiles LZ4). false = datos invalidos, cerrar la conexion. */
    private fun onFrame(p: ByteArray, len: Int): Boolean {
        val result = synchronized(lock) {
            val a = assembler
            val res = if (a == null) FrameAssembler.PARTIAL else a.apply(p, len)   // sin HELLO aun: ignorar
            if (res == FrameAssembler.FRAME_DONE) dirty = true
            res
        }
        if (result == FrameAssembler.ERROR) {
            Log.e(TAG, "mensaje de video invalido")
            return false
        }
        if (result == FrameAssembler.FRAME_DONE) signalRender()
        return true
    }

    /** Hilo que copia el ultimo cuadro a un Bitmap y lo dibuja; si llegan varios, dibuja solo el ultimo. */
    private fun renderLoop() {
        while (!stopped) {
            try {
                renderSignal.poll(250, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                return
            }
            var bmp: Bitmap? = null
            var h: SurfaceHolder? = null
            synchronized(lock) {
                val b = bitmap
                val buf = fbBuffer
                if (dirty && b != null && buf != null && holder != null) {
                    dirty = false
                    buf.rewind()
                    b.copyPixelsFromBuffer(buf)
                    bmp = b
                    h = holder
                }
            }
            val bm = bmp ?: continue
            val hd = h ?: continue
            var c: Canvas? = null
            try {
                c = hd.lockCanvas()
                if (c != null) {
                    dst.set(0, 0, c.width, c.height)
                    c.drawBitmap(bm, null, dst, paint)
                }
            } catch (_: Exception) {
                // la superficie se destruyo mientras se dibujaba
            } finally {
                if (c != null) try { hd.unlockCanvasAndPost(c) } catch (_: Exception) {}
            }
            if (c != null && !firstDrawn) {
                firstDrawn = true
                cb.onFirstFrame()
            }
        }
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
