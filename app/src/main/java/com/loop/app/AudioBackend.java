package com.loop.app;

import android.content.Context;

/** Una forma de sacar y meter audio del celular. Hay dos: Oboe (rápida) y la clásica (compatibilidad). */
public interface AudioBackend {
    /** @return null si arrancó bien, o un mensaje de error legible. */
    String start(Context ctx);

    void stop();

    String getLastError();

    /** Nombre corto para mostrar: "Oboe" o "Clásico". */
    String name();

    /** Resumen técnico para la pantalla de ajustes. */
    String describe();

    /** Estimación de la latencia de ida y vuelta en frames (para el valor inicial, antes de calibrar). */
    int estimateRoundTripFrames();

    /** true si el sistema cortó el audio (por ejemplo, se enchufaron o sacaron auriculares) y hay que reiniciar. */
    boolean needsRestart();
}
