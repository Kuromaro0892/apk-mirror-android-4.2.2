package com.example.mirrorapk;

/**
 * Descompresor LZ4 (formato "block") en Java puro, sin dependencias.
 * Funciona en Android 4.2 y superior. Es seguro: cualquier dato corrupto devuelve -1
 * en lugar de leer o escribir fuera de los arreglos.
 */
final class Lz4 {
    private Lz4() {}

    /**
     * @param src    datos comprimidos
     * @param srcOff inicio de los datos en src
     * @param srcLen largo de los datos comprimidos
     * @param dst    destino
     * @param dstLen cantidad exacta de bytes que se esperan (dst debe tener al menos dstLen)
     * @return bytes descomprimidos, o -1 si los datos son invalidos
     */
    static int decompress(byte[] src, int srcOff, int srcLen, byte[] dst, int dstLen) {
        int sp = srcOff;
        final int sEnd = srcOff + srcLen;
        int dp = 0;
        while (sp < sEnd) {
            final int token = src[sp++] & 0xFF;

            int lit = token >>> 4;
            if (lit == 15) {
                int b;
                do {
                    if (sp >= sEnd) return -1;
                    b = src[sp++] & 0xFF;
                    lit += b;
                    if (lit < 0) return -1;
                } while (b == 255);
            }
            if (lit > sEnd - sp || lit > dstLen - dp) return -1;
            System.arraycopy(src, sp, dst, dp, lit);
            sp += lit;
            dp += lit;
            if (sp >= sEnd) break;                     // la ultima secuencia solo trae literales

            if (sEnd - sp < 2) return -1;
            final int offset = (src[sp] & 0xFF) | ((src[sp + 1] & 0xFF) << 8);
            sp += 2;
            if (offset == 0 || offset > dp) return -1;

            int ml = token & 15;
            if (ml == 15) {
                int b;
                do {
                    if (sp >= sEnd) return -1;
                    b = src[sp++] & 0xFF;
                    ml += b;
                    if (ml < 0) return -1;
                } while (b == 255);
            }
            ml += 4;
            if (ml > dstLen - dp) return -1;

            int mp = dp - offset;
            if (offset >= ml) {
                System.arraycopy(dst, mp, dst, dp, ml);
                dp += ml;
            } else {                                   // las copias se solapan: byte a byte
                for (int i = 0; i < ml; i++) dst[dp++] = dst[mp++];
            }
        }
        return dp;
    }
}
