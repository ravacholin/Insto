# Mac y televisores con Omniremote: multimedia, volumen relativo, consultas y enlaces

Insto ya encendía, apagaba, ajustaba el volumen absoluto y silenciaba los dispositivos de Omniremote. Ahora también
aprovecha lo que la API externa v1 de Omniremote ya expone para la Mac y el volumen relativo, **sin comandos nuevos
en el contrato Binder/AIDL** y sin tocar Omniremote. Contrato de referencia:
[`EXTERNAL-CONTROL-API.md` de Omniremote](https://github.com/ravacholin/omniremote/blob/main/docs/EXTERNAL-CONTROL-API.md).

## Qué se puede pedir

| Capacidad | Ejemplos | Operación de Omniremote | Tipo |
| --- | --- | --- | --- |
| Reproducir | «Reanudá Spotify en la Mac» | `MAC_MEDIA_LIST` + `MAC_MEDIA_KEY` `PLAY` | multimedia dirigida |
| Pausar | «Pausá YouTube en la Mac» | `MAC_MEDIA_KEY` `PAUSE` | multimedia dirigida |
| Alternar | «Play pausa en la iMac» | `MAC_MEDIA_KEY` `PLAY_PAUSE` | multimedia dirigida |
| Pista siguiente / anterior | «Pasá de canción en la Mac», «Volvé a la canción anterior en la iMac» | `MAC_MEDIA_KEY` `FAST_FORWARD` / `REWIND` | multimedia dirigida |
| Mostrar el reproductor o la pestaña | «Mostrame Spotify en la Mac», «Traé YouTube al frente en la iMac» | `MAC_MEDIA_REVEAL` | multimedia dirigida |
| Abrir un enlace | «Abrí este video en la Mac», «Abrí https://… en la iMac» | `MAC_OPEN_LINK` | acción |
| Subir o bajar el volumen | «Subí (un poco) el volumen de la iMac» | `KEY` `VOL_UP` / `VOL_DOWN` | acción |
| Subir o bajar N puntos | «Bajá diez puntos el volumen de la computadora» | `GET_STATE` + `SET_VOLUME` | acción |
| Consultar volumen | «¿A qué volumen está la iMac?» | `GET_STATE` | consulta |
| Consultar silencio | «¿Está silenciada la iMac?», «¿Está muteada la Mac?» | `GET_STATE` | consulta |
| Consultar conexión | «¿Está accesible la iMac?» | `GET_STATE` | consulta |
| Consultar reproducción | «¿Está reproduciendo Spotify en la Mac?» | `MAC_MEDIA_LIST` (+ `MAC_MEDIA_STATE`) | consulta |
| Enumerar reproductores | «¿Qué reproductores están abiertos en la Mac?» | `MAC_MEDIA_LIST` | consulta |
| Dormir la pantalla | «Apagá la pantalla de la Mac», «Dormí la pantalla de la iMac» | `POWER_OFF` | acción |

«Apagá la Mac» también se resuelve como **dormir la pantalla**: en macOS `POWER_OFF` no apaga la computadora, y la
respuesta lo dice («La computadora sigue encendida»).

El volumen relativo por tecla vale también para televisores que anuncian `VOL_UP` y `VOL_DOWN` (Samsung, Android TV).
Las órdenes multimedia, los enlaces y el reposo de pantalla son solo para dispositivos de tipo `MACOS`: pedirlas a un
televisor responde que no es una Mac, sin redirigirlas a otro lado.

## Capacidades nuevas

Todas usan el adaptador existente (`OmniremoteAdapter` → `OmniremoteLocalProvider`), la misma conexión Binder,
catálogo, autenticación por firma, cerrojo por dispositivo, identificadores de ejecución, recuperación y métricas.

| Capacidad | Parámetros | Clase (`OmniremoteAdapter.Kind`) |
| --- | --- | --- |
| `omniremote_volume_step` | `device`, `direction` (`up`, `down`), `points` opcional (1–100) | `ACTION` |
| `omniremote_state` | `device`, `field` (`volume`, `muted`, `reachable`) | `QUERY` (solo lectura) |
| `omniremote_media` | `device`, `operation` (`play`, `pause`, `play_pause`, `next`, `previous`, `reveal`), `player` opcional | `MEDIA` |
| `omniremote_media_query` | `device`, `player` opcional | `QUERY` (solo lectura) |
| `omniremote_open_link` | `device`, `url` (http o https, hasta 2000 caracteres) | `ACTION` |
| `omniremote_display_sleep` | `device` | `ACTION` |

`player` admite `spotify` (app o web), `spotify_app`, `spotify_web`, `youtube` y `youtube_music`. No hay valor para
Apple Music. Las capacidades existentes (`omniremote_power`, `omniremote_volume`, `omniremote_mute`) son de clase
`SETTING` y no cambian.

Cada capacidad se ofrece solo si `getDevice` la anuncia (`commands`, `keys`, `stateFields` y `type`). Una instalación
anterior de Omniremote que no anuncia `MAC_*` ni `keys` sigue funcionando con lo que sí anuncia; Ajustes → Omniremote
lista, por dispositivo, exactamente las funciones admitidas.

## Multimedia dirigida y Apple Music

Insto solo controla **Spotify (app)**, **Spotify en Chrome**, **YouTube en Chrome** y **YouTube Music en Chrome**.
Omniremote puede seguir informando Apple Music (`MUSIC`) en `MAC_MEDIA_LIST`: Insto descarta esa fuente al leer la
lista, antes de cualquier elección, así que nunca la lista, la sugiere ni la controla. Pedir Apple Music por nombre
responde «Insto no controla Apple Music» sin enviar nada. Nunca se usan las teclas genéricas `PLAY`/`PAUSE` de la Mac,
que podrían terminar en Apple Music: toda orden multimedia va por `MAC_MEDIA_KEY` a una fuente concreta.

Cómo se elige la fuente (`OmniremoteMac.choose`):

1. Se piden las fuentes con `MAC_MEDIA_LIST` en el momento (los `sourceId` son efímeros).
2. Se filtran por lo que nombró la persona. «Spotify» abarca la app y la web; «la app de Spotify» o «Spotify nativo»
   es solo la app; «Spotify web» o «Spotify en Chrome», solo la pestaña; «YouTube» nunca es YouTube Music.
3. Si queda una sola, es esa. Si quedan varias, solo el estado informado desempata: pausar, pasar de pista o mostrar
   actúan sobre la que suena; reanudar, sobre la que está en pausa.
4. Si sigue habiendo más de una, Insto pregunta (resultado `NEEDS_INPUT`) y no envía nada: «Decime "la app de
   Spotify" o "Spotify web"». Omniremote no informa títulos de pestañas, así que dos pestañas de YouTube en el mismo
   estado no se pueden distinguir: Insto lo dice y pide dejar abierta la que se quiere controlar.
5. Si la fuente cambió entre la lista y la tecla (Chrome reiniciado, pestaña cerrada: `SOURCE_CHANGED` o
   `UNKNOWN_SOURCE`, rechazados antes de actuar), Insto vuelve a listar **una** vez y reintenta con un identificador
   de ejecución derivado distinto. Si no hay fuente compatible abierta, responde sin enviar nada, con la pista de
   Omniremote cuando la hay (JavaScript de Chrome, permiso de Automatización).

## Volumen relativo y consultas

- Sin cantidad o con «un poco»: una tecla `VOL_UP`/`VOL_DOWN` (en la Mac, un paso de macOS, ~6 %). La Mac informa el
  nivel resultante; un televisor que no lo informa queda como «enviada».
- Con cantidad («diez puntos», «15 %»): Insto lee el volumen con `GET_STATE`, calcula el destino dentro de 0–100 y lo
  fija con `SET_VOLUME`, verificado como cualquier ajuste absoluto. Si no pudo leer el volumen, **no cambia nada**.
- «Al 30 %» sigue siendo un ajuste absoluto (la forma de siempre).
- Una consulta sin respuesta nunca se toma como volumen cero, silencio ni dispositivo apagado: se responde «no
  informó» (incierto) o, para la conexión, «no responde ahora; eso no confirma un apagado».

## Enlaces

`MAC_OPEN_LINK` recibe un enlace dado por la persona en el pedido («Abrí https://… en la Mac») o compartido o
seleccionado con Insto en la sesión («Abrí este enlace/video en la iMac»). Solo `http` y `https` con host, sin
credenciales ni espacios; nunca otros esquemas (`javascript:`, `file:`, `intent:`…). Más de un enlace: se pide abrir
uno por vez. Sin enlace: se pide compartirlo. Nunca se inventa una dirección. La respuesta distingue la apertura de la
reproducción: «Abrí el enlace en la iMac. Eso no confirma que se esté reproduciendo».

## Enrutamiento

- El parser determinista (`OmniremoteCommands.parse`) reconoce voseo y variantes («pausá», «poné en pausa»,
  «reanudá», «seguí con», «pasá de canción», «subile el volumen a…», «está muteada…»), con o sin signos de pregunta.
- Las formas nuevas siempre nombran un destino. Se evalúan aunque el teléfono tenga su propia lectura local:
  «Pausá Spotify» sigue siendo del teléfono; «Pausá Spotify en la Mac» va a Omniremote. Si el destino no es un
  dispositivo ni un alias conocido y no suena a uno («subí el volumen de la música»), queda la lectura local, sin
  consultar a Omniremote. Si suena a uno (Mac, iMac, compu, tele…) y no existe, Insto responde que no lo encontró en
  lugar de actuar sobre el teléfono.
- «En el celular», «en 5 minutos» o una orden compuesta («… y apagá la luz») no se toman como destino remoto.
- Estas órdenes se resuelven antes de Gemini Decisions, así que no terminan en ChatGPT ni en el agente. Las
  instrucciones de Decisions además aclaran que controlar o consultar la tele o la Mac es del teléfono.
- Alias: los de Ajustes → Omniremote, más nombre y habitación del dispositivo, como hasta ahora.
- Aprendizaje: una corrección de destino («esto era para Insto») funciona como con cualquier orden. Las órdenes de
  capacidades de dispositivos externos no se memorizan como frases resueltas por IA (política existente de
  `AiResolved`), así que una frase nueva se resuelve siempre contra el catálogo vigente.
- Bitácora y Actividad: se registran como las órdenes de Omniremote existentes, con su resumen («iMac · pause ·
  spotify»). Rutinas y planes estructurados de Instinct aceptan las capacidades nuevas como cualquier capacidad tipada
  del catálogo publicado (`docs/instinct-catalog.json`).

## Resultados y robustez

| Respuesta de Omniremote | Resultado en Insto |
| --- | --- |
| `VERIFIED` | completada y verificada |
| `SENT` | enviada (`HANDOFF`): enlace abierto, pantalla a dormir, pista siguiente; para reanudar/pausar sin el estado esperado, incierta |
| `UNCERTAIN`, sin respuesta, conexión perdida después de enviar | incierta: «revisá antes de repetir» |
| `REJECTED`, `UNSUPPORTED`, conexión que no llegó a enviar | rechazada o no compatible, nada se ejecutó |

- Cada orden tiene un único identificador de ejecución remoto derivado del de Insto. Omniremote deduplica un envío
  idéntico; cuando Insto calcula los argumentos (fuente multimedia, volumen por puntos), primero consulta el recibo
  de ese identificador para que una repetición nunca mande una orden distinta. Las teclas relativas no se repiten
  ante un resultado desconocido.
- La recuperación tras perder la conexión consulta `getExecution` con el identificador original (y el de reintento
  multimedia); solo un recibo `VERIFIED` cuenta como prueba.
- Las consultas usan identificadores nuevos y no se recuperan ni se repiten (`ActionEffect.READ_ONLY`).
- Todo corre fuera del hilo principal y comparte la conexión: una orden multimedia hace dos transacciones
  (lista + tecla) sobre el mismo binding.

## Pendiente de validar en una iMac M1 real

Las pruebas usan un Omniremote simulado. Falta comprobar en el equipo:

1. Spotify app y Spotify en Chrome abiertos a la vez: «pausá Spotify en la iMac» pregunta; «pausá la app de Spotify»
   y «pausá Spotify web» actúan sobre cada uno.
2. Dos pestañas de YouTube, una sonando: «pausá YouTube en la iMac» pausa la que suena; ambas sonando, pregunta.
3. Apple Music abierta y sonando junto a Spotify: no aparece en «¿qué reproductores están abiertos?» y nunca se pausa.
4. Chrome reiniciado entre pedidos: la orden siguiente funciona sin repetir el pedido.
5. Chrome sin «Permitir JavaScript desde eventos de Apple»: la respuesta lo indica.
6. «Bajá diez puntos el volumen de la iMac» desde 50 deja 40; «subí el volumen» informa el nivel.
7. «Abrí este video en la iMac» desde un enlace compartido abre Chrome o el navegador predeterminado.
8. «Apagá la pantalla de la iMac» duerme la pantalla; la sesión SSH sigue respondiendo después.
9. Latencia de una orden multimedia (lista + tecla por SSH) con la Mac despierta y con la pantalla dormida.
10. «¿Está accesible la iMac?» con la Mac dormida o fuera de la red responde «no responde ahora».

Limitaciones conocidas: Omniremote no expone títulos de pestañas, así que dos pestañas iguales en el mismo estado
requieren intervención; las órdenes diferidas por voz («pausá Spotify en la Mac en 5 minutos») no se reconocen como
remotas y siguen el enrutamiento general.
