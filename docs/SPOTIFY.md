# Spotify en Insto

## Qué comprobar en el teléfono

1. Actualizá Insto con una compilación firmada con la misma clave que tu instalación existente, sin desinstalar la app. En **Ajustes → Spotify**, tocá **Probar conexión**. Leé por separado la renovación, el catálogo, los permisos y el dispositivo activo.
2. Si aparece **Autorizar reproducción**, completá el consentimiento de Spotify y volvé a Insto. La autorización anterior se conserva hasta que llegue y se guarde una nueva autorización con los permisos de reproducción. Si Spotify rechazó la autorización almacenada, usá **Reconectar**.
3. Con Spotify cerrado, decí «Reproducí Billordo en Spotify». Insto usa el reproductor activo o el dispositivo que es este teléfono. Si necesita preparar el reproductor, abre Spotify, espera hasta 15 s a que Spotify Connect lo anuncie y continúa con el mismo pedido, sin que tengas que repetirlo (ver «Fiabilidad de la reproducción»).
4. Confirmá que el dispositivo suena. Si Spotify se abrió, volvé a Insto para ver la confirmación. Probá también una canción, un álbum o una playlist específica.
5. Decí «Pausá Spotify» y «Reanudá Spotify». Probá con Spotify en segundo plano, sin dispositivo activo y con otro dispositivo activo. Si cambiás de dispositivo desde Spotify mientras se verifica la orden, Insto puede dejar el resultado sin confirmar.
6. Si aparece un error, verificá que Insto siga visible. Podés tocar **Abrir búsqueda en Spotify** si querés pasar a buscar. En **Ajustes → Spotify → Último error**, tocá **Copiar diagnóstico**. Volvé a entrar a esa sección después de reiniciar Insto para comprobar que el error se conservó. El Centro de salud incluye esos datos en **Exportar informe sanitizado**.
7. Para confirmar el estado en Ajustes, volvé a ejecutar **Probar conexión** después de una reproducción verificada. La prueba comprueba conexión, alcance de los permisos y el dispositivo disponible. La confirmación de reproducción proviene del último pedido observado por la Web API.

## Contrato y límites

El repositorio oficial de ejemplos permite contrastar el intercambio PKCE y el cliente oficial de TypeScript permite contrastar los endpoints de búsqueda, dispositivos y Player. La documentación directa de Spotify quedó bloqueada por la política de red de este entorno. La política vigente aplicada a la app concreta debe confirmarse en el Dashboard y con la respuesta del teléfono. [Ejemplo oficial PKCE](https://github.com/spotify/web-api-examples/tree/master/authorization/authorization_code_pkce) · [Cliente oficial](https://github.com/spotify/spotify-web-api-ts-sdk/tree/main/src/endpoints)

- El flujo de Spotify usa Authorization Code con PKCE S256 y el redirect de loopback registrado. La renovación envía el Client ID que corresponde a la autorización guardada. El permiso histórico `playlist-read-private` permite consultar playlists privadas. `user-modify-playback-state` permite enviar la orden y `user-read-playback-state` consultar dispositivos y verificarla. [PKCE](https://developer.spotify.com/documentation/web-api/tutorials/code-pkce-flow) · [Renovación](https://developer.spotify.com/documentation/web-api/tutorials/refreshing-tokens) · [Permisos](https://developer.spotify.com/documentation/web-api/concepts/scopes)
- Se usa el país asociado al token de usuario en la búsqueda. Si se especifica `market`, Spotify documenta un código ISO 3166-1 alfa-2. La búsqueda pide hasta diez elementos por tipo. Spotify puede restringir endpoints y campos según el modo y antigüedad de la aplicación. Un 403 sin motivo concluyente puede depender de esas restricciones, del acceso de la cuenta o del endpoint. Una renovación correcta solo confirma el intercambio OAuth. [Búsqueda](https://developer.spotify.com/documentation/web-api/reference/search) · [Modos de acceso](https://developer.spotify.com/documentation/web-api/concepts/quota-modes) · [Migración de febrero de 2026](https://developer.spotify.com/documentation/web-api/tutorials/february-2026-migration-guide)
- El control por Web API requiere Premium en la cuenta que reproduce y un dispositivo de Spotify Connect que admita control remoto. En modo de desarrollo Spotify también aplica condiciones al dueño de la app y a las cuentas autorizadas. Insto da prioridad al dispositivo activo. Sin uno activo, inicia por ID el dispositivo que es este teléfono (ver «Fiabilidad de la reproducción»); una computadora, un televisor, un parlante u otro teléfono inactivos nunca se eligen en silencio. Si hace falta, pide a Android abrir Spotify y acota la espera por un reproductor. Si Android impide abrirlo o Spotify sigue sin anunciar un destino compatible, Insto informa el error y permite reintentar. La verificación usa el estado del reproductor. Nunca invoca el endpoint de transferencia. Un HTTP 204 confirma la recepción de la orden. Para confirmar el resultado, Insto requiere que coincidan el dispositivo y, en pedidos por nombre, la URI de la pista o el contexto de reproducción. [Inicio y reanudación](https://developer.spotify.com/documentation/web-api/reference/start-a-users-playback) · [Pausa](https://developer.spotify.com/documentation/web-api/reference/pause-a-users-playback) · [Dispositivos](https://developer.spotify.com/documentation/web-api/reference/get-a-users-available-devices) · [Estado](https://developer.spotify.com/documentation/web-api/reference/get-information-about-the-users-current-playback) · [Transferencia](https://developer.spotify.com/documentation/web-api/reference/transfer-a-users-playback)
- App Remote es una alternativa oficial para controlar la app Android instalada. Requiere el SDK, la configuración de aplicación Android en Spotify, la autorización específica de App Remote y una conexión inicial a Spotify. Puede recibir eventos del reproductor. Spotify documenta que reproducir una pista concreta por URI con App Remote requiere Premium y recomienda consultar la capacidad de reproducción a demanda. Para resolver nombres Insto todavía necesita una fuente de URIs. Incorporarlo requeriría validar el registro y las firmas de Insto, la cuenta y sus permisos en un teléfono. Esta implementación usa la Web API. [Spotify Android SDK](https://github.com/spotify/android-sdk) · [App Remote](https://github.com/spotify/android-sdk/tree/master/app-remote-lib)
- Los diagnósticos incluyen los últimos doce intentos y el último error, sin texto de la orden ni identificadores de usuario o dispositivo. Solo se conservan frases y motivos reconocidos de Spotify y UUID de correlación de las cabeceras de solicitud admitidas. Una respuesta desconocida conserva etapa, endpoint y código HTTP.

## Nombres de música (1.54.0)

- **Catálogo personal** (`music-catalog.json`, en `noBackupFilesDir`): top artists de corto y mediano plazo, artistas
  seguidos, artistas de las reproducciones recientes y de los álbumes guardados, y nombres de las playlists propias, cada
  uno con nombre, id, uri y un peso de 0 a 1. Lo arma `MusicCatalogBuilder`; lo pide `MusicCatalogRefresh` en segundo
  plano (al abrir el panel, Ajustes › Spotify o después de un pedido de música), como mucho una vez cada 24 h y, tras un
  fallo, no antes de una hora. Un 429 deja puesto el enfriamiento de `SpotifyWebApi`. Sin los cuatro permisos nuevos no
  se pide nada.
- **Resolución** (`MusicNameResolver`, puro): alias primero (`music-aliases.json`), después el catálogo. La similitud
  (`MusicSimilarity`) es 0,8 × Jaro-Winkler sobre la clave fonética (`MusicPhonetics`) + 0,2 × Jaccard de palabras,
  más 0,05 × peso. Umbrales en `MusicThresholds`: 0,90 / 0,75; dos opciones a menos de 0,05 son una duda.
- **Búsqueda** (`SpotifyLookup`): artistas con similitud + popularidad/100 × 0,15; temas con artista solo si el artista
  suena ≥ 0,8, y un reintento con `track:"…" artist:"…"`; pedidos sin tipo con « de »: hasta tres cortes
  (`MusicSplits`). Si nada supera 0,75, el comportamiento anterior.
- **Duda** (`MusicChoicePolicy`, `MusicChoices`): «¿Cuál?» en el panel, etapa `CHOICE` del diagnóstico, 8 s de espera.
- **Diagnóstico**: `spotify-health.json` guarda además `music_resolutions` (las últimas diez: lo oído, lo corregido,
  la puntuación y lo elegido) para el Centro de salud. `report()` las quita: no salen en el informe exportado.


Desde 1.57.0, lo que sigue reemplaza parte de esta sección: el peso ya no suma a la similitud, la popularidad (que
Spotify dejó de mandar en febrero de 2026) no cuenta, no hay «comportamiento anterior» por debajo de 0,75 y la duda
espera 12 s sin reproducir nada al vencer.

## Reconocimiento musical especializado (1.57.0)

Objetivo: que Insto reconozca mejor los nombres musicales mal transcriptos, aprenda de las correcciones y reproduzca
menos cosas equivocadas, sin cambiar la transcripción general ni el camino rápido.

### Diagnóstico inicial (lo que había en 1.56.0)

- El catálogo guardaba solo artistas y playlists; temas y álbumes no se resolvían contra lo personal.
- `MusicChoicePolicy.decide` con una sola opción en duda la reproducía; «¿Cuál?» sin respuesta en 8 s reproducía la
  primera; con nada ≥ 0,75 sonaba `lookup.fallback`, el primer resultado de Spotify aunque no se pareciera.
- El peso personal sumaba hasta 0,05 a la similitud: podía convertir una duda en un reemplazo.
- Los alias no tenían tipo: un alias aprendido de un tema podía cambiar un pedido de artista. «No era esto» borraba
  todos los alias del nombre (`forget`) y el rechazo vivía solo en memoria 3 minutos.
- Un título exacto con un artista que apenas se parecía podía sonar en silencio.
- La clave fonética era una sola: rioplatense. No cubría el inglés dicho por hispanohablantes («jed», «de pródiyi»,
  «eisi disi»), siglas, ni palabras pegadas o separadas.

### Arquitectura (componentes reutilizados y nuevos)

Se reutilizan `SpotifyService`, `SpotifyLookup`, `MusicNameResolver`, `MusicChoicePolicy`, `MusicChoices`,
`MusicLearning`, `MusicCatalogRefresh`, `VocabularyHintProvider`, `GroqTranscriber`,
`TranscriptionCircuitBreaker.shared` y `DurableFiles`. No hay servicios, workers, sondeos ni proveedores nuevos.

- **Catálogo** (`MusicCatalogStore.kt`, formato 3): artistas, temas, álbumes y playlists. Cada entrada: nombre, tipo,
  id, uri, artistas, álbum (en un tema), peso 0..1 por tipo, procedencia (`TOP`, `FOLLOWED`, `RECENT`, `SAVED`,
  `SAVED_ALBUMS`, `PLAYLIST`, `CONFIRMED`), reproducciones y última fecha. Fuentes: `me/top/artists` (corto y mediano plazo),
  `me/top/tracks`, `me/following`, `me/player/recently-played`, `me/tracks`, `me/albums`, `me/playlists`, y lo que
  Insto reprodujo y la persona confirmó (eligió o corrigió). Mismos permisos que 1.54.0: no se pide ninguno nuevo.
  Límites por tipo: 250 artistas, 200 temas, 100 álbumes, 100 playlists (los temas nunca desplazan artistas). Cada
  fuente se pide y se degrada por separado: un 403/404 o una respuesta rara conserva lo anterior de esa fuente; un 429
  corta el resto (enfriamiento de `SpotifyWebApi`) y conserva lo anterior; una autorización vencida corta todo. Lo
  confirmado desde Insto siempre se conserva. Lee los formatos 1 y 2 sin perder nada; escritura atómica; un archivo dañado se
  aparta y se sigue con el anterior. Las claves fonéticas no se guardan: se calculan en memoria con caché LRU.
  «Actualizar catálogo» en Ajustes no pide más de una vez cada 10 minutos. Nunca se sincroniza en el camino del pedido.
  Desde 1.103.1, `me/albums` se pide en páginas de 20 hasta 50 álbumes, porque cada álbum trae sus temas y la respuesta
  entera podía pasar el tope de 1 MB, que no cambia. Una página demasiado grande se reintenta una vez con la mitad. Si
  falla una página, se usan las anteriores y la fuente queda como fallida. Los álbumes (`SAVED_ALBUMS`) fallan aparte de
  los temas (`SAVED`): en el formato 2 compartían la procedencia, y al leerlo se separan por tipo. El diagnóstico
  distingue «Spotify devolvió una respuesta demasiado grande», sin contenido ni datos personales.
- **Fonética** (`MusicMatching.kt`): se mantienen Jaro-Winkler y Jaccard. Cada nombre tiene formas alternativas
  acotadas: rioplatense, inglés, inglés dicho por hispanohablantes, alemán/nórdico a la criolla (eu → oi, sch, ø, ß),
  ll → l, siglas deletreadas con letras inglesas o castellanas («eisi disi» → AC/DC); lo oído, además, con «c» dura y
  sin «de»/«di» inicial («de pródiyi» → The Prodigy). Distancia de edición fonética ponderada (vocales y pares
  cercanos b/p, d/t, g/k, s/z, y/j, l/r, m/n, i/y cuestan menos). Similitud por forma: 0,8 × (½ JW + ½ edición) + 0,2 ×
  Jaccard; las formas alternativas valen 0,98. Penaliza nombres cortos (claves ≤ 4 letras) y limita a 0,88 un parecido
  no exacto con claves ≤ 5 letras («Crip» no es «Creep» en silencio). La similitud fonética, la escrita, el peso
  personal y la popularidad se guardan por separado (`MusicCandidate`); solo la similitud decide.
- **Decisión** (`MusicChoicePolicy`): un nombre exacto y único suena; uno ≥ 0,90 suena solo si la segunda opción queda
  a 0,10 o más (`FUZZY_GAP`); si no, se pregunta con 1 a 3 opciones («¿Es esto?» con una). Debajo de 0,75 no se
  decide. Título exacto y artista que no se parece: nunca más que una duda (`MusicScoring.pair`). Versiones distintas
  (en vivo, acústico, remix) son opciones distintas; las remasterizaciones son la misma.
- **Alias** (`MusicAliasStore.kt`, formato 2): lo oído, el nombre canónico, la uri, el artista, el tipo, el estado
  (`CONFIRMED`, `INFERRED`, `REJECTED`), confirmaciones y rechazos. Solo se usan los confirmados y del mismo tipo de
  entidad. Una inferencia (la recuperación acertó sin preguntar) es una pista y nunca se confirma sola. «No era esto»
  marca rechazada solo esa entidad para ese nombre (los demás alias quedan) y lo rechazado no vuelve por ningún camino
  (alias, catálogo, reintento, búsqueda). La preferencia de escucha no es un alias: es el peso del catálogo.
- **Vocabulario de Whisper**: los nombres canónicos confirmados (nunca lo mal oído) y después los artistas más
  escuchados, dentro del mismo cupo de 12 y de 180 caracteres, en el mismo lugar del prompt general. Un cambio de
  alias invalida el prompt (`VocabularyHintProvider`).
- **Historial que no impone**: si el catálogo corrigió el nombre en silencio, lo pedido de verdad se busca también, en
  paralelo, y todas las opciones se juzgan contra lo oído: «Bilardo» suena Bilardo aunque se escuche mucho a Billordo.

### Recuperación progresiva

1. **Camino rápido, sin cambios**: alias confirmado con uri o entrada exacta y única del catálogo → sin buscar;
   si no, la búsqueda de siempre. Las opciones del catálogo entran sin costar pedidos. Una decisión clara no hace nada
   más.
2. **Local**: hasta 2 variantes de escritura (`MusicVariants`: «jed» → head, «de» → the, palabras juntas, «c» dura)
   contra el catálogo.
3. **Segunda escucha** (ver abajo).
4. **Remota**: hasta 3 búsquedas más (lo oído la segunda vez, las variantes, el título sin el artista, un corte
   título/artista), deduplicadas por texto normalizado y tipo en `SpotifyLookup`, con la misma autorización y el mismo
   enfriamiento. Cada resultado se juzga contra lo oído, nunca contra la variante.

Un solo presupuesto (`MusicRecoveryBudget`): 9 s, 3 búsquedas, una segunda escucha; ninguna etapa reintenta. Un 429 o un
error de red cortan la recuperación y queda lo que había. Sin una opción confiable: pregunta; si no hay opciones o no se
elige, no suena nada (`NOT_FOUND`, `UNCHOSEN`).

**Asistencia de IA (etapa 4 del pedido): no implementada.** La recuperación determinística y la segunda escucha van
primero, no hay evidencia todavía de que no alcancen, y no suma dependencias. Si se agrega, solo con un proveedor que
Insto ya tiene, como generador de candidatos validados contra entidades reales, y desactivable.

### Segunda escucha

- Solo para un pedido de música **hablado** que quedó sin resolver con confianza, con la recuperación y la segunda
  escucha activadas, una vez por pedido. Nunca para un pedido escrito, sin audio, con el audio de otra sesión o cuando
  la decisión ya es clara.
- Al admitir el pedido, el panel presta el audio original (`MusicAudio.offer`): un enlace duro (o una copia) en
  `cacheDir/music-rehear`, atado a ese pedido. Se borra al usarse, al terminar la resolución, al empezar otra escucha,
  con otro pedido o a los 90 s. `SpotifyAccount` no conoce el micrófono ni la UI: recibe un `MusicRehearer`.
- `MusicRehearTranscriber` usa el mismo `GroqTranscriber` (clave, modelo e idioma de la persona; mismos campos) con un
  prompt musical corto (`MusicRehearPrompt`: «Pedido de música en Spotify. Nombres posibles: …», hasta 8 nombres reales
  y 110 tokens estimados, sin lo mal oído) y el mismo circuito de Groq (`TranscriptionCircuitBreaker.shared`): con el
  circuito abierto o sin clave no sube nada; una cuota agotada lo abre como siempre. No escribe en los diagnósticos de
  la transcripción general. Tiempo máximo: 6 s dentro del presupuesto.
- De la segunda hipótesis se toma solo el nombre (y el artista de un tema o álbum); tipo y acción quedan los de la
  primera. Cada opción se juzga con las dos escuchas: la segunda suma como mucho 0,3 sobre lo que la primera ya
  respaldaba (`MusicJudge`), así un nombre del prompt que Whisper repite sin haberlo oído no gana solo. Una segunda
  escucha peor, vacía o fallida deja el resultado anterior.
- **Modelo**: la segunda escucha usa el modelo y el idioma que la persona eligió (por defecto Large V3 Turbo y
  castellano). Large V3 y la detección automática de idioma quedan para comparar con `compare-whisper.py --music`
  (configuraciones M4–M7); no se adoptan sin evidencia acústica. El modelo general no cambia.

### Ajustes, diagnóstico y privacidad

- Ajustes › Spotify › **Reconocimiento musical**: «Reconocimiento especializado», «Segunda escucha automática»,
  «Aprender nombres corregidos» (todos activados; apagarlos vuelve al comportamiento de esa parte sin llamadas de más),
  cuántos artistas, temas, álbumes y playlists reconoce, «Actualizar catálogo» y los nombres aprendidos con su estado
  (deducido, rechazado) y «Borrar» por entrada.
- Centro de salud › **Nombres de música**: lo oído, el tipo, las opciones del catálogo, la similitud fonética y la
  escrita, la distancia con la segunda, el origen (búsqueda, catálogo, alias, recuperación, segunda escucha), si usó un
  alias, la decisión antes de recuperar, búsquedas extra, segunda escucha (resultado, modelo, lo oído), corrección
  posterior, el motivo y los milisegundos por etapa. Solo en el teléfono: `report()` lo sigue quitando del informe. Nunca
  tokens, claves ni audio.

### Latencia y consumo

- Pedido claro (la mayoría): las mismas consultas que 1.56.0 (`SpotifyPlaybackReliabilityTest`: 6 en caliente).
- Corrección silenciosa del catálogo: una búsqueda más, en paralelo.
- Pedido dudoso con recuperación: hasta 3 búsquedas y una transcripción de Groq más (audio de pocos segundos; Groq
  factura un mínimo de 10 s por pedido), dentro de 9 s. Sin audio, solo las búsquedas.
- Duda: hasta 12 s esperando la elección (fuera del presupuesto de reproducción, como antes).

### Pruebas y evaluación

- JVM: `MusicMemoryTest` (catálogo y alias), `MusicRecoveryTest` (variantes, prompt, presupuesto, audio prestado,
  segunda hipótesis), `MusicResolutionSafetyTest` (lo que suena y lo que no contra una Web API simulada),
  `MusicNameResolverTest`, `MusicRecognitionBenchmarkTest`.
- `MusicRecognitionBenchmarkTest` compara, **solo con texto**, 63 casos (`music-recognition-cases.json`) con el motor
  de 1.56.0 y el de 1.57.0 y escribe `app/build/reports/music-benchmark.json`. Al escribir esto: 1.56.0 acierta 36,
  pregunta bien 10, reproduce mal 7; 1.57.0 acierta 39, pregunta bien 14, reproduce mal 0. Es evidencia de la lógica,
  no del reconocimiento acústico.
- **Validación acústica: pendiente.** Procedimiento reproducible: grabá los pedidos de
  `scripts/voice/music-cases.example.json` (55 casos; m4a o wav, en `audios/musica/`), copiá en «references» lo que
  Insto ofrecería (resultados de búsqueda y catálogo, sin lo mal oído), y corré
  `GROQ_API_KEY=… scripts/voice/compare-whisper.py casos.json --music --out musica.json`. Compará `name_ok` y
  `name_similarity` de M1 (primera escucha) con M4 (segunda escucha) y M5–M7 (Large V3, idioma automático), y la
  latencia y el costo. En el teléfono: decí 10 nombres difíciles con la segunda escucha encendida y apagada y mirá el
  Centro de salud.
- Límites: Spotify puede restringir endpoints del catálogo por modo de la app (cada fuente se degrada sola); la búsqueda
  devuelve como mucho 10 por tipo; la popularidad ya no llega; Groq factura 10 s mínimos por transcripción y su cuota
  puede cortar la segunda escucha (el pedido sigue con lo que tenía).

## Fiabilidad de la reproducción (1.56.0)

Antes de 1.56.0, con Spotify cerrado, «Reproducí Billordo en Spotify» abría Spotify y no sonaba nada; la misma orden,
repetida, sí sonaba. Causas encontradas en el código:

- **Espera fija y corta.** Después de abrir Spotify, `startPlayer()` miraba los dispositivos con pausas fijas (0,3 a
  2 s) dentro de un límite de 9 s que incluía el tiempo de cada consulta HTTP: un arranque en frío de 8 a 12 s se
  abandonaba justo antes de que Spotify Connect anunciara el teléfono.
- **El 404 después de abrir Spotify no se recuperaba.** `execute()` solo reintentaba un `404 NO_DEVICE` si no se había
  pedido abrir Spotify (`attempt.playerLaunch == null`): justo cuando el reproductor recién anunciado todavía no
  aceptaba órdenes, el pedido terminaba.
- **El mismo teléfono con el mismo ID se rechazaba.** Al recuperarse de un 404 sobre un registro viejo del teléfono, la
  espera descartaba el dispositivo que había fallado salvo que estuviera activo; Spotify vuelve a anunciar el teléfono
  con el mismo ID e inactivo, así que nunca se aceptaba.
- **La recuperación volvía a abrir Spotify.** Con el panel ya cerrado (Spotify en primer plano), Android no deja a
  Insto abrir otra app y la recuperación fallaba al instante.
- **Todo en serie.** La lista de dispositivos se pedía después de resolver la música; los permisos de reproducción se
  comprobaban después de buscar (y de preguntar «¿Cuál?»).

### Flujo

1. **Orden interpretada.** Token (la renovación existente, serializada) y permisos de reproducción, antes de cualquier
   efecto visible.
2. **Contenido identificado** y, al mismo tiempo, una lectura de Spotify Connect (`GET /me/player/devices`, sin efecto
   visible, con su propio registro de diagnóstico). La lectura se reutiliza si tiene menos de 2,5 s; si hubo «¿Cuál?»,
   se vuelve a leer. Spotify nunca se abre mientras se espera una elección en el panel.
3. **Preparación del reproductor** (`SpotifyTargets`): el dispositivo activo (aunque sea remoto: es la elección del
   usuario); si no hay, el que es este teléfono: la pista de un éxito anterior (`SpotifyDeviceHint`, 6 h, solo en
   memoria), el nombre de Spotify Connect igual al nombre o modelo del teléfono, o el único teléfono que nada
   contradice. Una computadora, un televisor, un parlante u otro teléfono (otro nombre) nunca se eligen en silencio.
4. **Apertura de Spotify solicitada** (`AndroidSpotifyHost`), solo si Insto está en pantalla, el teléfono desbloqueado y
   el pedido vigente. Cada rechazo tiene su motivo: no instalado, pantalla bloqueada, Insto en segundo plano, pedido
   cancelado, Android lo rechazó. Que Android acepte abrirlo no es «Spotify listo».
5. **Dispositivo disponible.** Pausas crecientes (0,25 · 0,4 · 0,6 · 0,9 · 1,2 y después cada 1,5 s) hasta 15 s desde
   la apertura, medidos con reloj monotónico e incluyendo la latencia HTTP; antes, si Android avisa un cambio en la
   sesión de Spotify (con acceso a notificaciones; sin él, solo las pausas), pero nunca más de una lectura cada 0,4 s.
   Vale el dispositivo nuevo, el que es este teléfono por evidencia o, en una recuperación, el mismo que falló una vez
   activo o pasados 1,5 s. Un dispositivo que se activó en otro lado no se toma.
6. **Orden enviada** (una escritura, con `device_id` si el destino está inactivo), 7. **aceptada**, 8. **reproducción
   iniciada** y 9. **contenido confirmado** por `GET /me/player`: mismo dispositivo y la URI de la pista o del contexto.
   La comprobación lee enseguida y después a 0,3 · 0,5 · 0,8 · 1 · 1,2 · 1,5 s, hasta 4 s en caliente y 8 s tras un
   arranque en frío o una recuperación. Aceptado pero todavía sin sonar es «cargando», no un rechazo.
10. **Resultado final**, con «Reintentar» que reproduce exactamente el mismo contenido (`SpotifyRetryMemory`, 3 min,
   una vez, nunca después de «No era esto»): no vuelve a buscar ni a preguntar.

La tarjeta muestra, solo cuando dicen algo: «Buscando en Spotify…», «Preparando el reproductor…», «Esperando que
Spotify esté disponible…» (después de 1,2 s sin reproductor), «Recuperando la reproducción…» y «Reproduciendo…». Cerrar
el panel (por ejemplo, porque se abrió Spotify) no corta el pedido: corre en el alcance de fondo y el resultado queda
en el historial.

### Plazos y reintentos

Un solo presupuesto por pedido: desde que el contenido está identificado, 30 s para reproductor, arranque, escritura,
una recuperación y comprobación (`SpotifyTiming.PLAYBACK_MILLIS`); cada espera toma lo que queda y se reservan 4 s para
escribir y comprobar. Antes: autorización (8 s), catálogo (12 s) y la elección del usuario (8 s). Los límites de
`SpotifyStage` quedan como red de seguridad por encima.

| Situación | Comportamiento |
| --- | --- |
| Sin dispositivo | Abrir Spotify (si Android lo permite) y esperar con pausas crecientes, hasta 15 s |
| Dispositivo que desapareció antes de escribir | Nada se envió: actualizar la lista y recuperar una vez |
| 404 explícito por reproductor ausente | Recuperar el reproductor (abriendo Spotify si este pedido no lo abrió) y reescribir una vez la misma URI |
| Algo empezó a sonar durante la recuperación | No se interrumpe: «Spotify empezó a reproducir otra cosa…» |
| Lectura fallida (timeout, red, 5xx) mientras arranca o se comprueba | Se vuelve a leer dentro del presupuesto |
| Timeout, corte o 5xx en la escritura | Resultado incierto: se lee el reproductor; nunca se reenvía |
| 204 al reproducir | Se comprueba; no se reenvía |
| 401 | La renovación existente, una vez; la escritura rechazada se repite (no se ejecutó) |
| 403 | Se clasifica (Premium, restricción, acceso) y se informa, sin reintento |
| 429 | `Retry-After` y el enfriamiento compartido; nada más se consulta |
| Nueva orden multimedia o cancelación | `MediaPlaybackGate` cancela la espera y la recuperación al instante |

Una sola reescritura por falta de reproductor por pedido, y solo después de un rechazo definitivo (además de la repetición tras un 401, que Spotify no ejecutó).

### Diagnóstico

Cada intento suma, sin IDs, nombres de dispositivos ni lo pedido: `startup` (`warm`, `inactive`, `cold`), `phase` y
`failed_phase` (las diez etapas de arriba), `launch` (cómo respondió Android), `resolved_ms`, `probe_ms`, `launch_ms`,
`device_ms` (desde la apertura hasta el reproductor), `device_polls`, `accepted_ms`, `confirmed_ms`, `writes`,
`device_changed` y `recoveries` (`player_404`, `device_gone`, `uncertain_write_confirmed`, `devices_timeout`,
`devices_network`, `devices_server`). Ajustes › Spotify › Último error muestra la etapa del fallo, el arranque y la
apertura. Los nombres de música siguen aparte (`music_resolutions`).

### Validación en el teléfono (Android 16, Moto g max)

Las pruebas (`SpotifyPlaybackReliabilityTest`, `SpotifyWebApiTest`, `MediaPlaybackTest`) simulan Spotify Connect en
tiempo virtual; **no** prueban cómo se comporta Spotify en un teléfono. Para darlo por bueno, idealmente diez intentos
por escenario, con «Reproducí Billordo en Spotify» (y un tema, un álbum y una playlist):

| Escenario | Cómo prepararlo |
| --- | --- |
| Spotify abierto | En pantalla o en segundo plano, con algo en pausa |
| Quitado de recientes | Deslizarlo en Recientes (el proceso puede seguir vivo) |
| Detenido | Ajustes › Apps › Spotify › Forzar detención (no es lo mismo que quitarlo de recientes) |
| Sin reproducción reciente | Sin escuchar nada en el día, o después de cerrar sesión y volver a entrar |
| Después de reiniciar | Reiniciar el teléfono y no abrir Spotify |
| Red móvil lenta | Datos móviles con poca señal (o «Preferir 3G» si el teléfono lo ofrece) |
| Wi-Fi | La misma prueba en Wi-Fi |
| Otro dispositivo activo | Spotify sonando en una computadora o parlante: debe cambiar ahí, sin abrir el teléfono |
| Órdenes seguidas | Reproducir, pausar y cambiar de artista sin esperar el resultado anterior |

Anotar por escenario: reproducciones correctas con una sola orden (objetivo inicial ≥ 95 % con conexión, cuenta y
servicio normales; es un objetivo, no una garantía), latencia mediana y p95 (de la orden a la confirmación;
`duration_ms` y `confirmed_ms` del diagnóstico), recuperaciones automáticas (`recoveries`), aperturas sin reproducción,
falsos éxitos (la tarjeta dice «Reproduciendo» y no suena), escrituras duplicadas (`writes` > 1 sin `player_404`),
consultas de dispositivos (`device_polls`) y la diferencia entre `warm` y `cold`. Copiar el diagnóstico desde Ajustes ›
Spotify o exportar el informe del Centro de salud.

### Límites que dependen de Spotify o de Android

- Spotify Connect no dice qué dispositivo es este teléfono: Insto lo infiere (pista, nombre, aparición tras abrirlo).
  Con dos teléfonos sin nombres distinguibles y ninguno activo, informa la ambigüedad en vez de elegir.
- Los IDs de Spotify Connect pueden cambiar; la pista dura 6 h y solo en memoria.
- Android solo deja abrir Spotify mientras Insto está en pantalla (sin permisos de superposición ni accesibilidad, que
  Insto no usa). Desde Instinct, con el panel cerrado o el teléfono bloqueado, Insto informa el motivo y permite
  reintentar.
- Spotify puede aceptar la orden (204) y no empezar a sonar; Insto lo informa como «sin confirmar», nunca como éxito, y
  no reenvía.
- La Web API y la sesión local pueden diferir unos segundos; la sesión local solo adelanta la siguiente lectura, nunca
  confirma por sí sola. Sin acceso a notificaciones todo funciona con la Web API.
