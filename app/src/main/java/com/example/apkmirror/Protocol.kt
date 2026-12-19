package com.example.mirrorapk

/**
 * Protocolo sobre una sola conexion TCP. El telefono escucha y la PC se conecta.
 * Mensaje: [tipo: 1 byte][longitud: 4 bytes big-endian][payload].
 *
 * PC -> telefono
 *   HELLO  : width(u16) height(u16)      tamano del video
 *   CONFIG : SPS/PPS H.264 (Annex-B)     se reenvia antes de cada keyframe
 *   VIDEO  : flags(u8, bit0 = keyframe) + frame H.264 Annex-B
 *   AUDIO  : PCM s16le, 48000 Hz, estereo
 * Telefono -> PC
 *   TOUCH  : action(u8: 0 down, 1 move, 2 up) x(f32) y(f32)   normalizados 0..1
 */
object Protocol {
    const val PORT = 7777
    const val DISCOVERY_PORT = 7778   // UDP: la PC pregunta, el telefono responde

    const val T_HELLO = 0x01
    const val T_CONFIG = 0x02
    const val T_VIDEO = 0x03
    const val T_TOUCH = 0x10
    const val T_AUDIO = 0x20

    const val AUDIO_RATE = 48000
    const val MAX_PAYLOAD = 8 * 1024 * 1024
}
