package com.example.mirrorapk;

/**
 * Reconstruye la imagen de la PC a partir de mensajes T_FRAME.
 *
 * Cada mensaje trae un grupo de "tiles" (cuadros de TILE x TILE pixeles) que cambiaron,
 * comprimidos con LZ4. Aqui se descomprimen y se copian al framebuffer {@link #fb}.
 *
 * Payload de T_FRAME:
 *   flags(u8)  bit0 = ultimo mensaje del cuadro (ya se puede dibujar)
 *              bit1 = datos SIN comprimir
 *   ntiles(u16 big-endian)
 *   ulen(u32 big-endian)      tamano de los datos descomprimidos
 *   datos                     [indice de tile u16 little-endian] * ntiles
 *                             seguido de [pixeles TILE*TILE*bpp] * ntiles
 *
 * Los pixeles van en el formato nativo de android.graphics.Bitmap:
 *   bpp = 2 -> RGB_565   (little-endian)
 *   bpp = 4 -> ARGB_8888 (bytes R, G, B, A)
 * Las clases de este archivo no usan nada de Android para poder probarlas en una PC.
 */
public final class FrameAssembler {
    public static final int MAX_UNCOMPRESSED = 4 * 1024 * 1024;

    public static final int ERROR = -1;
    public static final int PARTIAL = 0;
    public static final int FRAME_DONE = 1;

    public final int w, h, bpp, tile, tilesX, tilesY;
    /** Imagen completa, fila a fila (w * h * bpp bytes). */
    public final byte[] fb;
    private byte[] scratch = new byte[64 * 1024];

    public FrameAssembler(int w, int h, int bpp, int tile) {
        if (w <= 0 || h <= 0 || (bpp != 2 && bpp != 4) || tile <= 0) throw new IllegalArgumentException();
        this.w = w;
        this.h = h;
        this.bpp = bpp;
        this.tile = tile;
        this.tilesX = (w + tile - 1) / tile;
        this.tilesY = (h + tile - 1) / tile;
        this.fb = new byte[w * h * bpp];
    }

    /** @return ERROR, PARTIAL o FRAME_DONE */
    public int apply(byte[] p, int len) {
        if (len < 7) return ERROR;
        final int flags = p[0] & 0xFF;
        final int n = ((p[1] & 0xFF) << 8) | (p[2] & 0xFF);
        final int ulen = ((p[3] & 0xFF) << 24) | ((p[4] & 0xFF) << 16) | ((p[5] & 0xFF) << 8) | (p[6] & 0xFF);
        final int tileBytes = tile * tile * bpp;
        if (n == 0) return (flags & 1) != 0 ? FRAME_DONE : PARTIAL;
        if (ulen != n * (2 + tileBytes) || ulen <= 0 || ulen > MAX_UNCOMPRESSED) return ERROR;

        final byte[] data;
        final int base;
        if ((flags & 2) != 0) {                       // sin comprimir
            if (len - 7 != ulen) return ERROR;
            data = p;
            base = 7;
        } else {
            if (scratch.length < ulen) scratch = new byte[ulen];
            if (Lz4.decompress(p, 7, len - 7, scratch, ulen) != ulen) return ERROR;
            data = scratch;
            base = 0;
        }

        final int rowBytes = tile * bpp;
        final int maxIdx = tilesX * tilesY;
        final int pix = base + n * 2;
        for (int i = 0; i < n; i++) {
            final int idx = (data[base + 2 * i] & 0xFF) | ((data[base + 2 * i + 1] & 0xFF) << 8);
            if (idx >= maxIdx) return ERROR;
            final int x0 = (idx % tilesX) * tile;
            final int y0 = (idx / tilesX) * tile;
            final int copyW = Math.min(tile, w - x0) * bpp;
            final int copyH = Math.min(tile, h - y0);
            int src = pix + i * tileBytes;
            int dst = (y0 * w + x0) * bpp;
            for (int r = 0; r < copyH; r++) {
                System.arraycopy(data, src, fb, dst, copyW);
                src += rowBytes;
                dst += w * bpp;
            }
        }
        return (flags & 1) != 0 ? FRAME_DONE : PARTIAL;
    }
}
