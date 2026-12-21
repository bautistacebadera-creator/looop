package com.loop.core;

import java.io.IOException;
import java.io.OutputStream;

/** Escribe WAV PCM 16 bit mono. */
public final class WavWriter {
    private WavWriter() {}

    public static void write(OutputStream os, short[] pcm, int sampleRate) throws IOException {
        int dataBytes = pcm.length * 2;
        byte[] h = new byte[44];
        put(h, 0, "RIFF");
        le32(h, 4, 36 + dataBytes);
        put(h, 8, "WAVE");
        put(h, 12, "fmt ");
        le32(h, 16, 16);
        le16(h, 20, 1);            // PCM
        le16(h, 22, 1);            // mono
        le32(h, 24, sampleRate);
        le32(h, 28, sampleRate * 2);
        le16(h, 32, 2);
        le16(h, 34, 16);
        put(h, 36, "data");
        le32(h, 40, dataBytes);
        os.write(h);
        byte[] buf = new byte[8192];
        int bi = 0;
        for (short s : pcm) {
            buf[bi++] = (byte) (s & 0xff);
            buf[bi++] = (byte) ((s >> 8) & 0xff);
            if (bi == buf.length) { os.write(buf, 0, bi); bi = 0; }
        }
        if (bi > 0) os.write(buf, 0, bi);
        os.flush();
    }

    private static void put(byte[] b, int o, String s) { for (int i = 0; i < s.length(); i++) b[o + i] = (byte) s.charAt(i); }
    private static void le16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    private static void le32(byte[] b, int o, int v) { le16(b, o, v); le16(b, o + 2, v >> 16); }
}
