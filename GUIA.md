# LOOP — cómo conseguir el APK desde el celular

No hace falta computadora. La app se compila en los servidores gratuitos de GitHub
y vos solo descargás el APK terminado.

## Paso 1 — Cuenta y repositorio (una sola vez)
1. Entrá a https://github.com desde el navegador del celular y creá una cuenta gratis.
2. Tocá **+** (arriba a la derecha) → **New repository**.
3. Nombre: `loop`. Dejalo en **Private** si querés. Tocá **Create repository**.

## Paso 2 — Subir los archivos
Subí el contenido de la carpeta LOOP **respetando las carpetas**.
Lo más simple: descomprimí `LOOP.zip` en el celular y en el repositorio tocá
**Add file → Upload files**; el navegador te deja elegir archivos o carpetas.
Si tu navegador no sube carpetas, usá **Add file → Create new file** y escribí la ruta
completa en el nombre (por ejemplo `app/src/main/java/com/loop/core/Track.java`);
GitHub crea las carpetas solo cuando escribís `/`.

IMPORTANTE: la carpeta `.github` (con punto adelante) tiene que subirse también,
es la que le dice a GitHub cómo compilar. Algunos exploradores de archivos la ocultan:
activá "mostrar archivos ocultos".

Al terminar tocá **Commit changes**.

## Paso 3 — Compilar
1. Pestaña **Actions**. Si aparece un botón verde para habilitar, tocalo.
2. Elegí **Compilar APK** → **Run workflow** → **Run workflow**.
3. Esperá entre 4 y 8 minutos. Un círculo amarillo girando = compilando; tilde verde = listo.

## Paso 4 — Descargar e instalar
1. Entrá a la ejecución terminada (tocá su nombre).
2. Abajo, en **Artifacts**, tocá **LOOP-apk** (se descarga un .zip; GitHub exige estar con sesión iniciada).
3. Descomprimí el zip y abrí `app-debug.apk`.
4. Android te va a pedir permitir "instalar apps de esta fuente" para tu navegador o administrador
   de archivos: aceptalo solo para este paso.
5. Abrí LOOP y dale permiso de micrófono.

## Si la compilación falla (tilde rojo)
Abrí la ejecución, tocá el paso rojo y copiá las últimas ~30 líneas del error.
Pasámelas tal cual y lo corregimos. Es esperable que haya que ajustar algo en
la primera compilación: nadie compiló todavía este código contra Android.

## Actualizar la app después
Cada vez que cambiemos archivos, los reemplazás en GitHub (abrís el archivo → ícono del lápiz →
pegás el contenido nuevo → Commit). Se compila solo y bajás el APK nuevo. Tus proyectos
guardados se conservan al instalar encima de la versión anterior.

## Sobre Termux
Compilar con Termux directamente en el celular no lo recomiendo: las herramientas oficiales
de Android (aapt2 y el SDK) están hechas para PC y funcionan solo con ajustes frágiles
según el modelo. GitHub Actions hace lo mismo sin tocar nada.

## Cómo se usa
- **NUEVO PROYECTO** → se abre el looper.
- Elegí BPM y cuántos **compases** dura cada capa (1, 2, 4, 8, 16, 32 o ✎ personalizado).
- **REC**: cuenta regresiva y graba. Al terminar los compases pasa solo a reproducir en loop.
- **REC de nuevo** mientras suena: arma una capa nueva que arranca sincronizada al próximo
  comienzo de ciclo. Tocar REC mientras está grabando cancela y descarta esa toma.
- **DESHACER** quita la última capa. **M** silencia una pista, el deslizador regula el volumen,
  **✕** la elimina, tocar el nombre la renombra.
- El BPM y los tiempos por compás se fijan mientras haya pistas (si no, se desincronizarían).
  Para cambiarlos hay que borrar todas las pistas.
- **⚙ Ajustes**: sonido del metrónomo, cuenta regresiva y compensación de latencia.
- **EXPORTAR** guarda un WAV con la mezcla, donde elijas.
- Los proyectos se guardan solos; volvé con **‹** para cerrarlos.
- Usá auriculares: si no, el micrófono capta el metrónomo y las otras capas.


---

# Versión 0.2 — qué cambió

**Latencia**
- El audio ahora usa **Oboe** (el motor de baja latencia de Google) con entrada y salida sincronizadas. Si en tu equipo no arranca, la app cae sola al motor clásico.
- **⚙ → LATENCIA → MEDIR AUTOMÁTICAMENTE**: mide cuánto tarda el sonido en ir y volver, y corrige las grabaciones para que queden en tempo. Hacelo una vez (sin auriculares, volumen alto, en silencio). Queda guardado.
- Arriba, debajo del nombre del proyecto, se ve el motor en uso y la latencia aplicada.
- **MONITOR**: escuchás lo que tocás a través de la app (usá auriculares).

**Opciones nuevas**
- **∞ (libre)**: la primera capa dura hasta que tocás REC otra vez; se ajusta al compás más cercano. Las capas siguientes usan el largo de la primera.
- **S** en cada pista: solo.
- **TAP**: marcás el tempo con toques.
- Volumen del metrónomo y volumen general (en ⚙).
- Tiempos por compás pasó a ⚙.

**Pendiente:** exportar a MP3.

# Cómo actualizar

1. Subí `src.zip` a tu repositorio (Add file → Upload files → Commit).
2. **Actions → Descomprimir → Run workflow** (en vista de computadora). Espera el tilde verde.
3. **Actions → Compilar APK → Run workflow**. Esta vez tarda más (8 a 12 minutos) porque descarga el kit de compilación nativo.
4. Bajá **LOOP-apk**, instalá encima de la versión anterior: tus proyectos se conservan.
