package com.loop.core;

import java.io.*;

/** Lectura/escritura de PCM16 little-endian crudo. */
public final class PcmIO {
    private PcmIO() {}

    public static void write(File f, short[] pcm) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp), 1 << 16)) {
            byte[] b = new byte[2];
            for (short s : pcm) { b[0] = (byte) s; b[1] = (byte) (s >> 8); os.write(b); }
        }
        if (f.exists() && !f.delete()) throw new IOException("No se pudo reemplazar " + f);
        if (!tmp.renameTo(f)) throw new IOException("No se pudo renombrar " + tmp);
    }

    public static short[] read(File f) throws IOException {
        long len = f.length();
        if (len % 2 != 0) throw new IOException("Archivo de audio corrupto: " + f.getName());
        short[] out = new short[(int) (len / 2)];
        try (InputStream is = new BufferedInputStream(new FileInputStream(f), 1 << 16)) {
            byte[] b = new byte[2];
            for (int i = 0; i < out.length; i++) {
                if (is.read(b) != 2) throw new IOException("Fin inesperado en " + f.getName());
                out[i] = (short) ((b[0] & 0xff) | (b[1] << 8));
            }
        }
        return out;
    }
}
