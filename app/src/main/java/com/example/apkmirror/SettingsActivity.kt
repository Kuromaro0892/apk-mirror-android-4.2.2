package com.example.mirrorapk

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

/** Pantalla de ajustes (oscura, con secciones). Se arma por codigo, sin librerias externas. */
class SettingsActivity : Activity() {

    private lateinit var content: LinearLayout
    private lateinit var orientationSubtitle: TextView
    private lateinit var ipSubtitle: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF212121.toInt())
            setPadding(dp(8), 0, dp(16), 0)
        }
        val back = TextView(this).apply {
            text = "←"; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setOnClickListener { finish() }
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(48), dp(56)))
        bar.addView(TextView(this).apply {
            text = "Ajustes"; textSize = 20f; setTextColor(Color.WHITE)
        })
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF424242.toInt())
            addView(content)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        section("Video")
        orientationSubtitle = row("Orientación", Prefs.orientationLabel(this)) { chooseOrientation() }
        divider()

        section("Entrada")
        switchRow("Enviar toques a la PC", "Tocar el celular mueve el mouse y hace clic",
            Prefs.sendTouch(this)) { Prefs.setSendTouch(this, it) }
        switchRow("Enviar el lápiz a la PC", "Presión, inclinación y botón (Windows 10 versión 1809 o superior)",
            Prefs.sendPen(this)) { Prefs.setSendPen(this, it) }
        switchRow("Mostrar botón de menú", "Botón flotante con acciones rápidas mientras se ve la PC",
            Prefs.showMenu(this)) { Prefs.setShowMenu(this, it) }
        divider()

        section("Conexión y Red")
        switchRow("Permitir conexión por Wi-Fi", "Si lo desactivas, solo funciona con cable USB",
            Prefs.allowWifi(this)) { Prefs.setAllowWifi(this, it) }
        ipSubtitle = row("Dirección IP y Red", ipStatusText()) { showManualIpDialog() }
        divider()

        section("Acerca de")
        row("ScreenBridge 1.0", "Puerto ${Protocol.PORT} (TCP) · descubrimiento ${Protocol.DISCOVERY_PORT} (UDP)") {}
    }

    private fun ipStatusText(): String {
        val manual = Prefs.manualIp(this)
        val auto = try {
            val ifs = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            val v4 = { ni: NetworkInterface -> ni.inetAddresses.toList().filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress }
            ifs.firstOrNull { ni -> ni.name.startsWith("wlan") || ni.name.startsWith("eth") || ni.name.startsWith("ap") }?.let(v4)
                ?: ifs.mapNotNull(v4).firstOrNull()
        } catch (_: Exception) { null }
        return if (manual != null) "Manual: $manual (Auto: ${auto ?: "ninguna"})" else "Automática: ${auto ?: "sin red"}"
    }

    private fun section(title: String) {
        content.addView(TextView(this).apply {
            text = title; textSize = 14f; setTextColor(0xFF29B6F6.toInt())
            setPadding(dp(16), dp(20), dp(16), dp(6))
        })
    }

    private fun divider() {
        content.addView(View(this).apply { setBackgroundColor(0xFF616161.toInt()) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(12) })
    }

    private fun texts(title: String, subtitle: String): Pair<LinearLayout, TextView> {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply { text = title; textSize = 18f; setTextColor(Color.WHITE) })
        val sub = TextView(this).apply { text = subtitle; textSize = 14f; setTextColor(0xFFBDBDBD.toInt()) }
        col.addView(sub)
        return Pair(col, sub)
    }

    private fun row(title: String, subtitle: String, onClick: () -> Unit): TextView {
        val (col, sub) = texts(title, subtitle)
        col.setPadding(dp(16), dp(12), dp(16), dp(12))
        col.setOnClickListener { onClick() }
        content.addView(col, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return sub
    }

    private fun switchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val (col, _) = texts(title, subtitle)
        line.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        line.addView(sw)
        line.setOnClickListener { sw.toggle() }
        content.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun chooseOrientation() {
        val labels = Prefs.ORIENTATIONS.map { it.second }.toTypedArray()
        val current = Prefs.ORIENTATIONS.indexOfFirst { it.first == Prefs.orientationKey(this) }.coerceAtLeast(0)
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Orientación")
            .setSingleChoiceItems(labels, current) { d, which ->
                Prefs.setOrientationKey(this, Prefs.ORIENTATIONS[which].first)
                orientationSubtitle.text = Prefs.orientationLabel(this)
                d.dismiss()
            }
            .setNegativeButton("CANCELAR", null)
            .show()
    }

    private fun showManualIpDialog() {
        val currentManual = Prefs.manualIp(this) ?: ""
        val input = EditText(this).apply {
            hint = "Ej: 192.168.1.50"
            setText(currentManual)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF888888.toInt())
        }
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Configurar IP Manual")
            .setMessage("Ingresa una IP manual (déjalo en blanco para usar detección automática):")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                val ip = input.text.toString().trim()
                Prefs.setManualIp(this, ip.takeIf { it.isNotEmpty() })
                ipSubtitle.text = ipStatusText()
            }
            .setNeutralButton("Usar automática") { _, _ ->
                Prefs.setManualIp(this, null)
                ipSubtitle.text = ipStatusText()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
