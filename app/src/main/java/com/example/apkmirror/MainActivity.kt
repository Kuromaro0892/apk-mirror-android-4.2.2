package com.example.mirrorapk

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

/** Pantalla de espera (estilo oscuro) y, al conectar, la PC a pantalla completa. */
class MainActivity : Activity(), SurfaceHolder.Callback, StreamServer.Callbacks {

    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var home: FrameLayout
    private lateinit var wifiText: TextView
    private lateinit var statusText: TextView
    private lateinit var menuBtn: TextView
    private lateinit var server: StreamServer
    private var multicastLock: WifiManager.MulticastLock? = null
    private var statusLine = "Iniciando servidor..."
    private var streaming = false
    private var videoW = 0
    private var videoH = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("screenbridge").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        surfaceView = SurfaceView(this).apply {
            holder.addCallback(this@MainActivity)
            setOnTouchListener { v, e -> onTouch(v, e) }
            setOnHoverListener { v, e -> onHover(v, e) }       // lapiz flotando sobre la pantalla
        }
        root.addView(surfaceView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))

        home = buildHome()
        root.addView(home, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        menuBtn = TextView(this).apply {
            text = "⋮"; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x88000000.toInt()) }
            visibility = View.GONE
            setOnClickListener { showMenu() }
        }
        root.addView(menuBtn, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(12), dp(12), 0)
        })

        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
        setContentView(root)

        server = StreamServer(this)
        server.allowWifi = Prefs.allowWifi(this)
        server.start()
    }

    override fun onResume() {
        super.onResume()
        requestedOrientation = Prefs.orientationValue(this)
        server.allowWifi = Prefs.allowWifi(this)
        menuBtn.visibility = if (streaming && Prefs.showMenu(this)) View.VISIBLE else View.GONE
        refreshHomeTexts()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateSystemUi()
    }

    override fun onDestroy() {
        try { multicastLock?.release() } catch (_: Exception) {}
        server.stop()
        super.onDestroy()
    }

    // ------------------------------------------------------------ pantalla de espera

    private fun buildHome(): FrameLayout {
        val h = FrameLayout(this)
        h.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF5B5B5B.toInt(), 0xFF3B3B3B.toInt()))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(72), dp(24), dp(48))
        }
        col.addView(IllustrationView(this), LinearLayout.LayoutParams(dp(220), dp(150)))

        val usbTitle = TextView(this).apply {
            text = "Conecta el cable USB"
            textSize = 30f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, dp(4))
            setOnClickListener { showUsbHelp() }
        }
        col.addView(usbTitle)

        val usbSubtitle = TextView(this).apply {
            text = "(Toca aquí para ver requisitos de depuración USB)"
            textSize = 13f; setTextColor(0xFFBDBDBD.toInt()); gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(14))
            setOnClickListener { showUsbHelp() }
        }
        col.addView(usbSubtitle)

        wifiText = TextView(this).apply {
            textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setOnClickListener { showIpConfigDialog() }
        }
        col.addView(wifiText)
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(col) }
        h.addView(scroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val icons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        icons.addView(icon(android.R.drawable.ic_menu_info_details) { showInfo() })
        icons.addView(icon(android.R.drawable.ic_menu_preferences) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        h.addView(icons, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply { setMargins(0, dp(10), dp(10), 0) })

        statusText = TextView(this).apply {
            textSize = 12f; setTextColor(0xFFBDBDBD.toInt()); gravity = Gravity.CENTER
        }
        h.addView(statusText, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ).apply { setMargins(dp(12), 0, dp(12), dp(10)) })
        return h
    }

    private fun icon(res: Int, onClick: () -> Unit) = ImageView(this).apply {
        setImageResource(res)
        setColorFilter(Color.WHITE)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        setOnClickListener { onClick() }
    }

    private fun showUsbHelp() {
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Permisos de Conexión USB")
            .setMessage(
                "Android requiere permisos de **Depuración USB** para permitir la conexión por cable:\n\n" +
                "1. Activa las Opciones de Desarrollador (pulsa 7 veces en 'Número de compilación' en los Ajustes del teléfono).\n" +
                "2. Activa **Depuración USB**.\n" +
                "3. Al conectar el cable a la PC, aparecerá una alerta pidiendo permiso para permitir la depuración RSA. Debes **aceptarla** en la pantalla del celular.\n" +
                "4. El programa de la PC iniciará la transmisión automáticamente una vez autorizado."
            )
            .setPositiveButton("OK", null).show()
    }

    private fun getWifiName(): String {
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val info = wifi.connectionInfo
            val ssid = info?.ssid
            if (ssid != null && ssid != "<unknown ssid>" && ssid != "0x") {
                return ssid.removePrefix("\"").removeSuffix("\"")
            }
        } catch (_: Exception) {}
        return "Wi-Fi"
    }

    private fun autoWifiIp(): String? = try {
        val ifs = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        val v4 = { ni: NetworkInterface ->
            ni.inetAddresses.toList().filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress
        }
        ifs.firstOrNull { ni -> ni.name.startsWith("wlan") || ni.name.startsWith("eth") || ni.name.startsWith("ap") }?.let(v4)
            ?: ifs.mapNotNull(v4).firstOrNull()
    } catch (_: Exception) {
        null
    }

    private fun wifiIp(): String? = Prefs.manualIp(this) ?: autoWifiIp()

    private fun refreshHomeTexts() {
        val ssid = getWifiName()
        val ip = wifiIp()
        val manual = Prefs.manualIp(this)
        val ipDisplay = if (manual != null) "$ip (manual)" else (ip ?: "sin red")
        val label = if (Prefs.allowWifi(this)) "Red: $ssid — IP: $ipDisplay\n(Toca aquí para configurar IP manual)" else "Conexión Wi-Fi desactivada"
        val s = SpannableString(label)
        val start = label.indexOf("Red:")
        if (start >= 0) s.setSpan(UnderlineSpan(), start, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        wifiText.text = s
        statusText.text = statusLine
    }

    private fun showIpConfigDialog() {
        val currentManual = Prefs.manualIp(this) ?: ""
        val input = EditText(this).apply {
            hint = "Ej: 192.168.1.50"
            setText(currentManual)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF888888.toInt())
        }
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Configuración de Red e IP")
            .setMessage("Red Wi-Fi: ${getWifiName()}\nIP automática: ${autoWifiIp() ?: "ninguna"}\n\nIngresa una IP manual (o déjala vacía para usar la automática):")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                val ip = input.text.toString().trim()
                Prefs.setManualIp(this, ip.takeIf { it.isNotEmpty() })
                refreshHomeTexts()
            }
            .setNeutralButton("Usar automática") { _, _ ->
                Prefs.setManualIp(this, null)
                refreshHomeTexts()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showInfo() {
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("ScreenBridge")
            .setMessage(
                "Usa este celular como segunda pantalla de tu PC.\n\n" +
                "Red actual: ${getWifiName()} (${wifiIp() ?: "sin red"})\n\n" +
                "Cable USB: activa la depuración USB y conéctalo; la PC abre esta app sola.\n" +
                "Wi-Fi: deja esta app abierta en la misma red que la PC.\n\n" +
                "Estado: $statusLine"
            )
            .setPositiveButton("OK", null).show()
    }

    // ------------------------------------------------------------ transmision

    private fun showMenu() {
        val touchOn = Prefs.sendTouch(this)
        val items = arrayOf(
            if (touchOn) "Desactivar toques hacia la PC" else "Activar toques hacia la PC",
            "Ajustes",
            "Desconectar"
        )
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setItems(items) { _, i ->
                when (i) {
                    0 -> Prefs.setSendTouch(this, !touchOn)
                    1 -> startActivity(Intent(this, SettingsActivity::class.java))
                    2 -> server.disconnectClient()
                }
            }.show()
    }

    private fun updateSystemUi() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (streaming) {
            (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        } else View.SYSTEM_UI_FLAG_VISIBLE
    }

    /** Ajusta la SurfaceView al aspecto del video (barras negras en lugar de estirar). */
    private fun fit() {
        val rw = root.width
        val rh = root.height
        if (videoW <= 0 || videoH <= 0 || rw <= 0 || rh <= 0) return
        val scale = minOf(rw.toFloat() / videoW, rh.toFloat() / videoH)
        val w = (videoW * scale).toInt()
        val h = (videoH * scale).toInt()
        val lp = surfaceView.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w; lp.height = h; lp.gravity = Gravity.CENTER
            surfaceView.layoutParams = lp
        }
    }

    private var lastPenMs = 0L

    private fun isPen(e: MotionEvent): Boolean {
        val t = e.getToolType(0)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    private fun penFlags(e: MotionEvent): Int {
        var f = 0
        // 2 = BUTTON_SECONDARY (boton lateral de lapices como el S Pen), 32 = BUTTON_STYLUS_PRIMARY (Android 6+)
        if ((e.buttonState and (2 or 32)) != 0) f = f or Protocol.PEN_FLAG_BARREL
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER) f = f or Protocol.PEN_FLAG_ERASER
        return f
    }

    private fun sendPenPoint(v: View, action: Int, e: MotionEvent, x: Float, y: Float, pressure: Float) {
        // La inclinacion solo la dan algunos lapices: AXIS_TILT = angulo desde la vertical, orientation = hacia donde.
        val tilt = e.getAxisValue(MotionEvent.AXIS_TILT).toDouble()
        val dir = e.orientation.toDouble()
        val tiltX = Math.toDegrees(Math.atan(Math.tan(tilt) * Math.sin(dir))).toFloat()
        val tiltY = Math.toDegrees(Math.atan(Math.tan(tilt) * -Math.cos(dir))).toFloat()
        server.sendPen(
            action, penFlags(e),
            (x / v.width).coerceIn(0f, 1f), (y / v.height).coerceIn(0f, 1f),
            pressure.coerceIn(0f, 1f), tiltX, tiltY
        )
    }

    private fun onPen(v: View, e: MotionEvent) {
        lastPenMs = System.currentTimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> sendPenPoint(v, Protocol.PEN_DOWN, e, e.x, e.y, e.pressure)
            MotionEvent.ACTION_MOVE -> {
                // los puntos intermedios que Android agrupa en un evento: trazos mas suaves
                for (i in 0 until e.historySize) {
                    sendPenPoint(v, Protocol.PEN_MOVE, e, e.getHistoricalX(i), e.getHistoricalY(i), e.getHistoricalPressure(i))
                }
                sendPenPoint(v, Protocol.PEN_MOVE, e, e.x, e.y, e.pressure)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> sendPenPoint(v, Protocol.PEN_UP, e, e.x, e.y, 0f)
        }
    }

    private fun onHover(v: View, e: MotionEvent): Boolean {
        if (!isPen(e) || !Prefs.sendPen(this) || v.width <= 0 || v.height <= 0) return false
        lastPenMs = System.currentTimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE ->
                sendPenPoint(v, Protocol.PEN_HOVER, e, e.x, e.y, 0f)
            MotionEvent.ACTION_HOVER_EXIT -> sendPenPoint(v, Protocol.PEN_LEAVE, e, e.x, e.y, 0f)
        }
        return true
    }

    private fun onTouch(v: View, e: MotionEvent): Boolean {
        if (v.width <= 0 || v.height <= 0) return true
        if (isPen(e) && Prefs.sendPen(this)) {
            onPen(v, e)
            return true
        }
        if (!Prefs.sendTouch(this)) return true
        // mientras se usa el lapiz se ignora la palma de la mano
        if (!isPen(e) && System.currentTimeMillis() - lastPenMs < 400) return true
        val action = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> 0
            MotionEvent.ACTION_MOVE -> 1
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 2
            else -> return true
        }
        server.sendTouch(action, (e.x / v.width).coerceIn(0f, 1f), (e.y / v.height).coerceIn(0f, 1f))
        return true
    }

    // ------------------------------------------------------------ Surface
    override fun surfaceCreated(holder: SurfaceHolder) = server.setHolder(holder)
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
        server.setHolder(holder)
    override fun surfaceDestroyed(holder: SurfaceHolder) = server.setHolder(null)

    // ------------------------------------------------------------ callbacks de red (hilo de red)
    override fun onVideoSize(w: Int, h: Int) {
        runOnUiThread { videoW = w; videoH = h; fit() }
    }

    override fun onClientChanged(connected: Boolean) {
        runOnUiThread {
            if (!connected) {
                streaming = false
                statusLine = "Servidor listo (puerto ${Protocol.PORT})"
                home.visibility = View.VISIBLE
                menuBtn.visibility = View.GONE
                updateSystemUi()
                refreshHomeTexts()
            }
        }
    }

    override fun onStatus(text: String) {
        runOnUiThread { statusLine = text; if (::statusText.isInitialized) statusText.text = text }
    }

    override fun onFirstFrame() {
        runOnUiThread {
            streaming = true
            home.visibility = View.GONE
            menuBtn.visibility = if (Prefs.showMenu(this)) View.VISIBLE else View.GONE
            updateSystemUi()
        }
    }
}

/** Dibujo propio: un monitor, un telefono y el cable que los une. */
class IllustrationView(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun screenGradient(r: RectF) =
        LinearGradient(r.left, r.top, r.right, r.bottom, 0xFF26C6DA.toInt(), 0xFF1565C0.toInt(), Shader.TileMode.CLAMP)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val dark = 0xFF2A2A2A.toInt()

        // monitor
        val mon = RectF(w * 0.03f, h * 0.06f, w * 0.72f, h * 0.68f)
        p.style = Paint.Style.FILL; p.color = dark
        c.drawRoundRect(mon, 14f, 14f, p)
        val scr =RectF(mon.left + 9f, mon.top + 9f, mon.right - 9f, mon.bottom - 9f)
        p.shader = screenGradient(scr); c.drawRoundRect(scr, 6f, 6f, p); p.shader = null
        p.color = dark
        c.drawRect(w * 0.31f, mon.bottom, w * 0.44f, h * 0.84f, p)
        c.drawRoundRect(RectF(w * 0.20f, h * 0.84f, w * 0.55f, h * 0.90f), 8f, 8f, p)

        // telefono
        val ph = RectF(w * 0.66f, h * 0.26f, w * 0.93f, h * 0.88f)
        p.color = 0xFF171717.toInt(); c.drawRoundRect(ph, 18f, 18f, p)
        val ps = RectF(ph.left + 6f, ph.top + 15f, ph.right - 6f, ph.bottom - 15f)
        p.shader = screenGradient(ps); c.drawRoundRect(ps, 5f, 5f, p); p.shader = null

        // cable
        p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = 0xFFEEEEEE.toInt()
        val path = Path()
        path.moveTo(ph.centerX(), ph.bottom)
        path.cubicTo(ph.centerX(), h * 0.99f, w * 0.60f, h * 0.99f, w * 0.55f, h * 0.87f)
        c.drawPath(path, p)
    }
}
