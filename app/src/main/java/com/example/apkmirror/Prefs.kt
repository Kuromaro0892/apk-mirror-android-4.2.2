package com.example.mirrorapk

import android.content.Context
import android.content.pm.ActivityInfo

/** Ajustes guardados en el telefono. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("screenbridge", Context.MODE_PRIVATE)

    /** (clave, texto, orientacion de Android) */
    val ORIENTATIONS = listOf(
        Triple("landscape", "Horizontal", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
        Triple("portrait", "Vertical", ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT),
        Triple("landscape_fixed", "Horizontal (fijo)", ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
        Triple("portrait_fixed", "Vertical (fijo)", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
        Triple("reverse_landscape", "Horizontal invertido (fijo)", ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
        Triple("reverse_portrait", "Vertical invertido (fijo)", ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT),
    )

    fun orientationKey(c: Context): String = sp(c).getString("orientation", "landscape") ?: "landscape"
    fun setOrientationKey(c: Context, key: String) = sp(c).edit().putString("orientation", key).apply()
    fun orientationLabel(c: Context): String = ORIENTATIONS.firstOrNull { it.first == orientationKey(c) }?.second ?: "Horizontal"
    fun orientationValue(c: Context): Int =
        ORIENTATIONS.firstOrNull { it.first == orientationKey(c) }?.third ?: ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

    fun sendTouch(c: Context) = sp(c).getBoolean("send_touch", true)
    fun setSendTouch(c: Context, v: Boolean) = sp(c).edit().putBoolean("send_touch", v).apply()

    fun sendPen(c: Context) = sp(c).getBoolean("send_pen", true)
    fun setSendPen(c: Context, v: Boolean) = sp(c).edit().putBoolean("send_pen", v).apply()

    fun showMenu(c: Context) = sp(c).getBoolean("show_menu", true)
    fun setShowMenu(c: Context, v: Boolean) = sp(c).edit().putBoolean("show_menu", v).apply()

    fun allowWifi(c: Context) = sp(c).getBoolean("allow_wifi", true)
    fun setAllowWifi(c: Context, v: Boolean) = sp(c).edit().putBoolean("allow_wifi", v).apply()

    fun manualIp(c: Context): String? = sp(c).getString("manual_ip", null)?.takeIf { it.isNotBlank() }
    fun setManualIp(c: Context, ip: String?) = sp(c).edit().putString("manual_ip", ip).apply()
}
