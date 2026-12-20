package com.example.mirrorapk

/**
 * Protocolo sobre una sola conexion TCP. El telefono escucha y la PC se conecta.
 * Mensaje: [tipo: 1 byte][longitud: 4 bytes big-endian][payload].
 *
 * PC -> telefono
 *   HELLO  : width(u16) height(u16) pixfmt(u8: 0 = RGB565, 1 = RGBA8888) tile(u8)
 *   FRAME  : tiles que cambiaron comprimidos con LZ4 (ver FrameAssembler.java)
 *   AUDIO  : PCM s16le, 48000 Hz, estereo
 * Telefono -> PC
 *   TOUCH  : action(u8: 0 down, 1 move, 2 up) x(f32) y(f32)                      normalizados 0..1
 *   PEN    : action(u8: 0 down, 1 move, 2 up, 3 hover, 4 salio del rango) flags(u8: bit0 boton, bit1 borrador)
 *            x(f32) y(f32) presion(f32 0..1) inclinacionX(f32 grados) inclinacionY(f32 grados)
 */
object Protocol {
    const val PORT = 7777
    const val DISCOVERY_PORT = 7778   // UDP: la PC pregunta, el telefono responde

    const val T_HELLO = 0x01
    const val T_CONFIG = 0x02
    const val T_VIDEO = 0x03
    const val T_FRAME = 0x04
    const val T_TOUCH = 0x10
    const val T_PEN = 0x12
    const val T_AUDIO = 0x20

    const val PIX_RGB565 = 0
    const val PIX_RGBA8888 = 1

    const val PEN_DOWN = 0
    const val PEN_MOVE = 1
    const val PEN_UP = 2
    const val PEN_HOVER = 3
    const val PEN_LEAVE = 4
    const val PEN_FLAG_BARREL = 1
    const val PEN_FLAG_ERASER = 2

    const val AUDIO_RATE = 48000
    const val MAX_PAYLOAD = 8 * 1024 * 1024
}
