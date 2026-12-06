# YewDroid

[English](#english) · [Español](#español) · [Dependencies / Dependencias](#dependencies--dependencias)

Repository / Repositorio: https://github.com/iecxiv/yewdroid

## English

YewDroid is a native Android client for YouTube and YouTube Music, written in Kotlin with Jetpack Compose. Search, playlists, channels and streams come from [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) and play through Media3/ExoPlayer. Downloads use yt-dlp, which runs inside the app through Chaquopy.

The project started as an Android adaptation of yewtube, a descendant of mps-youtube. The current app does not install or use yewtube.

Application ID and namespace: `iecxiv.yewdroid`.

### Features

- Five tabs: Search, Playlists, History, Subscriptions and Downloads. Settings open from the gear in the header.
- Search with a bordered text box (the border turns green while it has focus), a filter for YouTube (all, videos, channels, playlists) or YouTube Music (songs, videos, albums, playlists), search suggestions taken from your earlier searches (each one can be removed, or all cleared) and more results loaded as you scroll.
- Results can be videos, playlists and channels. Opening a playlist or a channel shows it inside the Search tab with a back arrow; a channel has its own tabs (for example videos, playlists, shorts and live streams, depending on the channel) and a Subscribe button.
- Every row shows the thumbnail with the duration over it whenever the length is known (live streams usually have none), the title and, depending on the "Columns" setting, the channel, views, date and video ID. The duration is shown in Search, inside playlists, in History and in channels.
- Row menu: play audio, play video, download audio or video, add to a playlist, remove (from History or from the open playlist), more from this channel, subscribe, share and open with another app.
- Playback mode, chosen above the results: only the tapped video, the tapped video and the rest of the page, or the tapped video and the videos YouTube suggests next. The current page can also be saved as a playlist.
- Local playlists: create, rename, delete, play, open and remove entries; changes are saved immediately.
- History: a track is recorded when it starts playing, without repeats (a track played again moves to the top). Entries can be removed one by one or the whole history cleared. The History setting turns recording on or off.
- Each track in History and in playlists keeps its channel, so "More from this channel" and Subscribe work there. Tracks saved before this existed have no channel until they are played again.
- Subscriptions: follow channels and open them from the Subscriptions tab. The tab can also be the one shown at startup.
- Player: a mini player and an expanded player with the controls below the video; full screen with the controls above the time bar (entered with the button, or by rotating the device while the expanded player is open); seek back and forward by 10 seconds; shuffle; repeat (off, the list, the track); a queue list where the playing entry is marked. The video keeps its position when it moves between the mini player, the expanded player and full screen.
- Playback runs in a media service with notification and lock-screen controls. Closing the app from the recents list stops playback and removes the notification.
- Settings: app language (System, English or Español), startup tab (Search, Playlists, History or Subscriptions), clearing the downloads list on close, permissions (notifications and battery optimization), audio and video format, maximum resolution with an option for videos that have no stream within it (play at the next higher resolution, or audio only), result order, result columns, show video, always repeat, history, encoding presets with their editor, YouTube cookies, backup and "About" (version and repository link). Results are sorted locally by the order setting; "date" is approximate and "rating" is not available.
- Downloads: audio and video with a format picker (yt-dlp), a queue, and a Downloads tab. A foreground service shows progress with a cancel button and announces the result. Files are saved in `Downloads/YewDroid`. The list survives closing the app until you remove entries, or is emptied on close if you turn that setting on; saved files are never deleted by it.
- Audio downloads can be converted with the encoding preset chosen in Settings (for example mp3) using the FFmpeg packaged in the app. Only the converted file is kept unless "Keep the original audio" is on. See [FFMPEG-INTEGRATION.md](FFMPEG-INTEGRATION.md).
- If YouTube asks to sign in, the app shows a clear message, retries downloads with other YouTube clients and lets you import a `cookies.txt` (Netscape format), with a guide shown first (secondary account, private export and risks). The cookies file is read by yt-dlp.
- Backup: export and import the library (playlists, history with each track's channel, subscriptions), the encoding presets and the settings in one JSON file, choosing which parts. The library and the subscriptions are merged into what exists; presets and settings replace the current ones. Cookies, the downloads list and the downloaded files are not included.
- Link opening in other Android apps and the Android share chooser.
- Embedded QuickJS-NG for the JavaScript challenges that yt-dlp needs.
- Playback progress: a thin line along the bottom of the thumbnail of every track that has played before, dark green with a lighter green part up to where it got last time (full when it played to the end). Tracks that never played show no line. Only plays made since this was added are counted; the progress is kept on the device and is not part of the backup.
- The header shows the app icon to the left of the title.
- Suggestions: when YouTube gives no related videos for a track, the queue uses that track's YouTube mix instead.
- No connection: the queue stays and the same track is tried again from where it stopped as soon as the network is back, and the screens say there is no connection instead of "Getting the video".

### Requirements and building

Building is designed for a **Linux x86_64** machine (the QuickJS and FFmpeg scripts use the NDK's Linux toolchain).

- Android 8.0 or newer, minimum API 26.
- Configured architectures: `arm64-v8a` and `x86_64`.
- Android Studio and a compatible JDK; the documented local setup uses JBR 21. Java/Kotlin source targets Java 17. Core library desugaring is enabled because NewPipe Extractor needs `java.nio` and `java.time` APIs that are missing on older Android versions.
- Android SDK Platform 35, a Linux Android NDK and CMake, installable from the SDK Manager.
- Python 3.13 on the build machine, with the tools required by Chaquopy.
- System packages (see below).

#### System dependencies (Debian / Ubuntu)

```sh
sudo apt update
sudo apt install build-essential pkg-config python3 gnupg git cmake
```

| Package | What it is for |
| --- | --- |
| `build-essential` | `gcc`, `make` and binutils (`objdump`, `strip`). FFmpeg's `configure` builds helper tools with the machine's native compiler; without it, it fails with `Host compiler lacks C11 support`. |
| `pkg-config` | FFmpeg finds libmp3lame, libvorbis and libogg through pkg-config. |
| `python3` | Runs `tools/prepare-media-sources.py` and the build scripts. |
| `gnupg` | `prepare-media-sources.py` verifies FFmpeg's signature with `gpg`. |
| `git`, `cmake` | Requirements of the QuickJS-NG build and the repository. |

On other distributions, install the equivalents. Before building FFmpeg, Gradle checks for `make`, `pkg-config`, `python3`, `gcc` and `objdump` and stops with a message listing any that are missing.

#### Steps

1. Clone this repository and open it in Android Studio.
2. In the SDK Manager, install platform 35, a Linux NDK and CMake. Gradle uses the newest NDK in the SDK; it also accepts `-PffmpegNdk=...`, `ANDROID_NDK_HOME` or `ANDROID_NDK_ROOT`.
3. Sync Gradle and run `:app:assembleDebug`, or build and install from Android Studio.
4. The `preBuild` step builds QuickJS-NG through `tools/build-quickjs-android.sh` for both architectures.
5. When `enableFfmpeg=true` is set in `gradle.properties`, `preBuild` also prepares and builds FFmpeg: it downloads and verifies the sources if missing (`prepareMediaSources`) and builds FFmpeg for both architectures (`buildFfmpeg`). The first build takes a long time; later builds reuse the result until `clean`, which deletes `app/build/generated`. To build without FFmpeg, use `-PenableFfmpeg=false`. Details and troubleshooting: [FFMPEG-INTEGRATION.md](FFMPEG-INTEGRATION.md).
6. A successful debug build produces `app/build/outputs/apk/debug/app-debug.apk`.

To check that FFmpeg is in the APK: `unzip -l app/build/outputs/apk/debug/app-debug.apk | grep -E "ffmpeg|ffprobe"`. In the app, Settings > Encoding says whether FFmpeg is included.

Changing a dependency does not replace building and testing on a device. A `Failed to resolve 'www.youtube.com'` error indicates a DNS resolution failure; that message alone does not establish that a video has been removed.

### Validation status

This README was rewritten from the source code of the native client. Nothing in it has been confirmed on a device for this version yet: the build and the features above (search filters, subscriptions as the startup tab, duration over thumbnails, the search box border, the channel kept in History and playlists and in backups, the player and downloads) still need to be compiled and tested. Results of earlier tests made on a previous version are not repeated here.

Also not checked: audio export on Android 8 and 9, the encoding profiles, the 16 KB alignment of the binaries, and license compatibility of a specific APK.

Known limitations: NewPipe Extractor reads YouTube's own internal interfaces, which are not a public API and can change without notice; searches, streams or suggestions may stop working until the library is updated. Without signing in, YouTube's suggestions are likely to differ from those of a personal account. Conversion covers audio only, its progress is indeterminate and, if the preset does not accept the downloaded extension, the client keeps the original without a warning. On Android 8 and 9, downloads are not exported to the public Downloads folder. The repository link in "About" opens only for people with access, because the repository is private.

### License

Original YewDroid contributions are offered under the GNU General Public License, version 3 or, at your option, any later version: `GPL-3.0-or-later`. The rights, licenses and notices of third-party components are retained.

GPLv3 text: https://www.gnu.org/licenses/gpl-3.0.html

NewPipe Extractor, which the app links, is licensed under GPL-3.0. This does not replace the dependencies' original licenses or make all bundled software the property of YewDroid. No personal-use-only or non-commercial restriction is added. The exact license wording for the combined work remains to be reviewed.

Before redistributing APKs, include the complete GPL text and the notices required by the dependencies actually packaged, and provide the corresponding source code and build instructions as required by the applicable licenses. If the APK includes FFmpeg, LAME, libogg or libvorbis, their licenses also apply (see FFMPEG-INTEGRATION.md). This README and its links are not substitutes for those materials. Adding them and reviewing a specific APK remain pending.

## Español

YewDroid es un cliente Android nativo para YouTube y YouTube Music, escrito en Kotlin con Jetpack Compose. La búsqueda, las listas, los canales y los flujos vienen de [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) y se reproducen con Media3/ExoPlayer. Las descargas usan yt-dlp, que se ejecuta dentro de la app mediante Chaquopy.

El proyecto nació como una adaptación de yewtube, descendiente de mps-youtube, a Android. La app actual no instala ni usa yewtube.

Identificador y namespace: `iecxiv.yewdroid`.

### Características

- Cinco pestañas: Buscar, Listas, Historial, Suscripciones y Descargas. Los ajustes se abren con la rueda de la cabecera.
- Búsqueda con un cuadro de texto con borde (el borde se vuelve verde con el foco), un filtro para YouTube (todo, vídeos, canales, listas) o YouTube Music (canciones, vídeos, álbumes, listas), sugerencias tomadas de tus búsquedas anteriores (cada una se puede quitar, o vaciarlas todas) y más resultados al desplazarte.
- Los resultados pueden ser vídeos, listas y canales. Abrir una lista o un canal lo muestra dentro de la pestaña Buscar con una flecha para volver; un canal tiene sus propias pestañas (por ejemplo vídeos, listas, shorts y directos, según el canal) y un botón Suscribirse.
- Cada fila muestra la miniatura con la duración encima siempre que se conozca (los directos suelen no tenerla), el título y, según el ajuste «Columnas», el canal, las vistas, la fecha y el ID del vídeo. La duración se ve en Buscar, dentro de las listas, en el Historial y en los canales.
- Menú de cada fila: reproducir audio, reproducir vídeo, descargar audio o vídeo, añadir a una lista, quitar (del Historial o de la lista abierta), más de este canal, suscribirse, compartir y abrir con otra app.
- Modo de reproducción, elegido sobre los resultados: solo el vídeo tocado, el vídeo tocado y el resto de la página, o el vídeo tocado y los que YouTube sugiere después. La página actual también se puede guardar como lista.
- Listas locales: crear, renombrar, borrar, reproducir, abrir y quitar elementos; los cambios se guardan al momento.
- Historial: una pista se guarda cuando empieza a sonar, sin repetidos (una pista reproducida otra vez sube al principio). Las entradas se pueden quitar una a una o vaciar todo el historial. El ajuste Historial activa o desactiva el registro.
- Cada pista del Historial y de las listas conserva su canal, así que «Más de este canal» y Suscribirse funcionan ahí. Las pistas guardadas antes de que esto existiera no tienen canal hasta que se reproducen de nuevo.
- Suscripciones: sigue canales y ábrelos desde la pestaña Suscripciones. Esa pestaña también puede ser la que se muestre al arrancar.
- Reproductor: un mini reproductor y un reproductor expandido con los controles bajo el vídeo; pantalla completa con los controles sobre la barra de tiempo (se entra con el botón o girando el dispositivo con el reproductor expandido abierto); saltos de 10 segundos atrás y adelante; aleatorio; repetir (desactivado, la lista, la pista); una lista de cola donde se marca la entrada que suena. El vídeo conserva su posición al pasar entre el mini, el expandido y la pantalla completa.
- La reproducción corre en un servicio multimedia con controles en la notificación y la pantalla de bloqueo. Cerrar la app desde la lista de recientes detiene la reproducción y quita la notificación.
- Ajustes: idioma de la app (Sistema, English o Español), pestaña de inicio (Buscar, Listas, Historial o Suscripciones), borrado de la lista de descargas al cerrar, permisos (notificaciones y optimización de batería), formato de audio y de vídeo, resolución máxima con una opción para los vídeos sin flujo dentro de ella (reproducir a la siguiente resolución superior, o solo audio), orden de resultados, columnas de resultados, mostrar vídeo, repetir siempre, historial, preajustes de codificación con su editor, cookies de YouTube, copia de seguridad y «Acerca de» (versión y enlace al repositorio). Los resultados se ordenan localmente según el ajuste de orden; «date» es aproximado y «rating» no está disponible.
- Descargas: de audio y de vídeo con selector de formato (yt-dlp), cola y pestaña Descargas. Un servicio en primer plano muestra el progreso con botón de cancelar y avisa al terminar. Los archivos se guardan en `Descargas/YewDroid`. La lista se conserva al cerrar la app hasta que quites entradas, o se vacía al cerrar si activas ese ajuste; los archivos guardados nunca se borran por eso.
- Las descargas de audio se pueden convertir con el preajuste de codificación elegido en Ajustes (por ejemplo mp3) mediante el FFmpeg empaquetado en la app. Solo se conserva el archivo convertido salvo que «Conservar el audio original» esté activado. Ver [FFMPEG-INTEGRATION.md](FFMPEG-INTEGRATION.md).
- Si YouTube pide iniciar sesión, la app muestra un mensaje claro, reintenta las descargas con otros clientes de YouTube y permite importar un `cookies.txt` (formato Netscape), con una guía previa (cuenta secundaria, exportación privada y riesgos). El archivo de cookies lo lee yt-dlp.
- Copia de seguridad: exporta e importa la biblioteca (listas, historial con el canal de cada pista, suscripciones), los preajustes de codificación y los ajustes en un solo archivo JSON, eligiendo qué partes. La biblioteca y las suscripciones se fusionan con lo que ya hay; los preajustes y los ajustes sustituyen a los actuales. Las cookies, la lista de descargas y los archivos descargados no se incluyen.
- Apertura de enlaces en otras apps Android y selector de compartir de Android.
- QuickJS-NG integrado para los desafíos JavaScript que necesita yt-dlp.
- Progreso de reproducción: una línea fina en el borde inferior de la miniatura de cada pista que ya ha sonado, verde oscuro con una parte verde más clara hasta donde llegó la última vez (completa si se reprodujo hasta el final). Las pistas que nunca han sonado no llevan línea. Solo cuentan las reproducciones hechas desde que existe esta función; el progreso se guarda en el dispositivo y no forma parte de la copia de seguridad.
- La cabecera muestra el icono de la app a la izquierda del título.
- Sugerencias: cuando YouTube no da vídeos relacionados para una pista, la cola usa el mix de YouTube de esa pista.
- Sin conexión: la cola se conserva y se reintenta la misma pista desde donde se quedó en cuanto vuelve la red, y las pantallas indican que no hay conexión en lugar de «Obteniendo el vídeo».

### Requisitos y compilación

La compilación está pensada para un equipo **Linux x86_64** (los scripts de QuickJS y FFmpeg usan la toolchain Linux del NDK).

- Dispositivo Android 8.0 o posterior, API 26 como mínimo.
- Arquitecturas configuradas: `arm64-v8a` y `x86_64`.
- Android Studio y un JDK compatible; la configuración local documentada utiliza JBR 21. El código Java/Kotlin tiene como objetivo Java 17. El desugaring de la biblioteca base está activado porque NewPipe Extractor necesita APIs de `java.nio` y `java.time` que faltan en versiones antiguas de Android.
- Android SDK Platform 35, Android NDK (Linux) y CMake, instalables desde el SDK Manager.
- Python 3.13 en el equipo de compilación, con las herramientas requeridas por Chaquopy.
- Paquetes del sistema (ver abajo).

#### Dependencias del sistema (Debian / Ubuntu)

```sh
sudo apt update
sudo apt install build-essential pkg-config python3 gnupg git cmake
```

| Paquete | Para qué se usa |
| --- | --- |
| `build-essential` | `gcc`, `make` y binutils (`objdump`, `strip`). El `configure` de FFmpeg compila herramientas auxiliares con el compilador nativo del equipo; sin él falla con `Host compiler lacks C11 support`. |
| `pkg-config` | FFmpeg localiza libmp3lame, libvorbis y libogg a través de pkg-config. |
| `python3` | Ejecuta `tools/prepare-media-sources.py` y los scripts de compilación. |
| `gnupg` | `prepare-media-sources.py` verifica la firma de FFmpeg con `gpg`. |
| `git`, `cmake` | Requisitos de la compilación de QuickJS-NG y del repositorio. |

En otras distribuciones, instala los equivalentes. Antes de compilar FFmpeg, Gradle comprueba `make`, `pkg-config`, `python3`, `gcc` y `objdump` y se detiene con un mensaje que lista los que faltan.

#### Pasos

1. Clona este repositorio y ábrelo en Android Studio.
2. Instala en el SDK Manager la plataforma 35, un NDK de Linux y CMake. Gradle usa el NDK más reciente del SDK; también admite `-PffmpegNdk=...`, `ANDROID_NDK_HOME` o `ANDROID_NDK_ROOT`.
3. Sincroniza Gradle y ejecuta `:app:assembleDebug`, o compila e instala con Android Studio.
4. El paso `preBuild` compila QuickJS-NG mediante `tools/build-quickjs-android.sh` para ambas arquitecturas.
5. Cuando `enableFfmpeg=true` está activado en `gradle.properties`, `preBuild` también prepara y compila FFmpeg: descarga y verifica las fuentes si faltan (`prepareMediaSources`) y compila FFmpeg para las dos arquitecturas (`buildFfmpeg`). La primera vez tarda bastante; después se reutiliza mientras no se haga `clean`, que borra `app/build/generated`. Para compilar sin FFmpeg, usa `-PenableFfmpeg=false`. Detalles y solución de problemas: [FFMPEG-INTEGRATION.md](FFMPEG-INTEGRATION.md).
6. La APK debug se genera en `app/build/outputs/apk/debug/app-debug.apk` cuando la compilación termina correctamente.

Para comprobar que FFmpeg está en la APK: `unzip -l app/build/outputs/apk/debug/app-debug.apk | grep -E "ffmpeg|ffprobe"`. En la app, Ajustes > Codificación indica si FFmpeg está incluido.

El cambio de una dependencia no sustituye la compilación y validación en un dispositivo. Un error `Failed to resolve 'www.youtube.com'` señala un fallo de resolución DNS; ese mensaje por sí solo no demuestra que el vídeo haya sido eliminado.

### Estado de validación

Este README se ha reescrito a partir del código fuente del cliente nativo. Nada de lo que contiene se ha confirmado todavía en un dispositivo con esta versión: la compilación y las funciones descritas (filtros de búsqueda, Suscripciones como pestaña de inicio, duración sobre las miniaturas, borde del cuadro de búsqueda, canal guardado en Historial, listas y copias de seguridad, reproductor y descargas) siguen pendientes de compilar y probar. Los resultados de pruebas anteriores hechas con una versión previa no se repiten aquí.

También sin comprobar: la exportación de audio en Android 8 y 9, los perfiles de codificación, la alineación de 16 KB de los binarios y la compatibilidad de licencias de una APK concreta.

Limitaciones conocidas: NewPipe Extractor lee las interfaces internas de YouTube, que no son una API pública y pueden cambiar sin aviso; las búsquedas, los flujos o las sugerencias pueden dejar de funcionar hasta que se actualice la biblioteca. Sin iniciar sesión, es probable que las sugerencias de YouTube no coincidan con las de una cuenta personal. La conversión solo cubre audio, su progreso es indeterminado y, si el preajuste no admite la extensión descargada, el cliente guarda el original sin avisar. En Android 8 y 9 las descargas no se exportan a la carpeta pública Descargas. El enlace del repositorio en «Acerca de» solo abre para quien tenga acceso, porque el repositorio es privado.

### Licencia

Las contribuciones originales de YewDroid se ofrecen bajo GNU General Public License, versión 3 o, a tu elección, cualquier versión posterior: `GPL-3.0-or-later`. Se mantienen los derechos, licencias y avisos de los componentes de terceros.

Texto de GPLv3: [https://www.gnu.org/licenses/gpl-3.0.html](https://www.gnu.org/licenses/gpl-3.0.html)

NewPipe Extractor, que la app enlaza, está licenciado bajo GPL-3.0. Esto no cambia las licencias originales de las dependencias ni convierte todo el software incluido en código propiedad de YewDroid. No se añade una restricción de uso personal o no comercial. La redacción exacta de la licencia de la obra combinada sigue pendiente de revisión.

Antes de redistribuir APKs, hay que incluir el texto completo de GPL y los avisos exigidos por las dependencias realmente empaquetadas, y facilitar el código fuente correspondiente y las instrucciones de compilación según las licencias aplicables. Si la APK incluye FFmpeg, LAME, libogg o libvorbis, también se aplican sus licencias (ver FFMPEG-INTEGRATION.md). El README y los enlaces no sustituyen esos materiales. Su incorporación y la revisión de una APK concreta siguen pendientes.

## Dependencies / Dependencias

Summary of the main components declared or incorporated by the reviewed configuration. This is not a complete APK inventory.

Resumen de los componentes principales declarados o incorporados por la configuración revisada. No es un inventario completo de una APK.

| Component / Componente | Version / Versión | Main license / Licencia principal | Source / Fuente |
| --- | --- | --- | --- |
| NewPipe Extractor | v0.26.5 | GPL-3.0 | [https://github.com/TeamNewPipe/NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) |
| Core library desugaring (`desugar_jdk_libs_nio`) | 2.1.5 | to be reviewed / por revisar | [https://github.com/google/desugar_jdk_libs](https://github.com/google/desugar_jdk_libs) |
| yt-dlp | 2026.12.06 | Unlicense; review bundled-code notices / revisar avisos de código incorporado | [https://github.com/yt-dlp/yt-dlp](https://github.com/yt-dlp/yt-dlp) |
| yt-dlp-ejs | 0.9.0 | Unlicense; wheels: additional MIT and ISC / MIT e ISC adicionales | [https://pypi.org/project/yt-dlp-ejs/0.8.0/](https://pypi.org/project/yt-dlp-ejs/0.8.0/) |
| Chaquopy | 17.2.0 | MIT | [https://github.com/chaquo/chaquopy](https://github.com/chaquo/chaquopy) |
| QuickJS-NG | v0.18.0 | MIT | [https://github.com/quickjs-ng/quickjs/tree/v0.18.0](https://github.com/quickjs-ng/quickjs/tree/v0.18.0) |
| Python | 3.13 | PSF-2.0 and incorporated-software notices / y avisos incorporados | [https://docs.python.org/3.13/license.html](https://docs.python.org/3.13/license.html) |
| AndroidX Media3 / ExoPlayer | 1.5.1 | Apache-2.0 | [https://github.com/androidx/media](https://github.com/androidx/media) |
| Kotlin Coroutines Android | 1.9.0 | Apache-2.0 | [https://github.com/Kotlin/kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) |
| FFmpeg (with `enableFfmpeg` / con `enableFfmpeg`) | 9.1 | LGPL-2.1-or-later (`--disable-gpl --disable-nonfree`) | [https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz) |
| LAME (with `enableFfmpeg` / con `enableFfmpeg`) | 3.100 | LGPL | [https://downloads.sourceforge.net/project/lame/lame/3.100/lame-3.100.tar.gz](https://downloads.sourceforge.net/project/lame/lame/3.100/lame-3.100.tar.gz) |
| libogg (with `enableFfmpeg` / con `enableFfmpeg`) | 1.3.6 | BSD-style (Xiph); review the bundled text / revisar el texto incluido | [https://downloads.xiph.org/releases/ogg/libogg-1.3.6.tar.xz](https://downloads.xiph.org/releases/ogg/libogg-1.3.6.tar.xz) |
| libvorbis (with `enableFfmpeg` / con `enableFfmpeg`) | 1.3.7 | BSD-style (Xiph); review the bundled text / revisar el texto incluido | [https://downloads.xiph.org/releases/vorbis/libvorbis-1.3.7.tar.xz](https://downloads.xiph.org/releases/vorbis/libvorbis-1.3.7.tar.xz) |

Compose (BOM 2024.12.01) with Material3 and extended icons, AndroidX Core 1.15.0, Activity Compose 1.9.3 and DataStore Preferences 1.1.7 are also declared in `app/build.gradle.kts`. A complete review must record their exact artifacts and licenses, the transitive dependencies resolved by Gradle and pip, and the APK's native libraries and resources.

Compose (BOM 2024.12.01) con Material3 e iconos extendidos, AndroidX Core 1.15.0, Activity Compose 1.9.3 y DataStore Preferences 1.1.7 también se declaran en `app/build.gradle.kts`. La revisión completa debe registrar sus artefactos y licencias exactos, las dependencias transitivas resueltas por Gradle y pip, y las bibliotecas nativas y recursos de la APK.

License compatibility / Compatibilidad de licencias: [https://www.gnu.org/licenses/license-list.html](https://www.gnu.org/licenses/license-list.html)

## Credits / Créditos

- NewPipe Extractor: [https://github.com/TeamNewPipe/NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)
- yt-dlp: [https://github.com/yt-dlp/yt-dlp](https://github.com/yt-dlp/yt-dlp)
- Origin of the project / Origen del proyecto: yewtube ([https://github.com/mps-youtube/yewtube](https://github.com/mps-youtube/yewtube)) and mps-youtube ([https://github.com/np1/mps-youtube](https://github.com/np1/mps-youtube)).
- Authors and contributors of all dependencies listed above / Autores y colaboradores de todas las dependencias anteriores.

YewDroid is not affiliated with YouTube or Google. Software licenses do not grant rights to third-party videos, audio or trademarks.

YewDroid no está afiliado a YouTube ni a Google. Las licencias del software no conceden derechos sobre los vídeos, el audio ni las marcas de terceros.
