# Insto mira · fase 1: la pantalla como contexto

Desde Insto 1.30.0. Cuando abrís Insto como **asistente del sistema** (gesto, botón de encendido, «Ok…» según el teléfono), el panel flotante puede ver el **texto** de la pantalla que había debajo y ofrecerlo como contexto: decís «resumime esto», «traducilo», «llamá a ese número» o «agendá esa fecha», o tocás un chip.

Solo lectura. No hay capturas de imagen (`canTakeScreenshot` sigue apagado), no se lee la pantalla por Accesibilidad, no hay acciones nuevas por Accesibilidad, no se piden permisos nuevos y no se usa la red para leer.

## Cómo funciona

1. Android abre la sesión de `PingVoiceInteractionSession`. Si `showFlags` incluye `SHOW_WITH_ASSIST`, Insto lanza el panel **igual que antes y en el acto** (la velocidad manda) con un `invocationId` nuevo, y deja la sesión viva, sin ventana (`setUiEnabled(false)`), hasta recibir `onHandleAssist` o hasta 1,5 s. Sin ese flag, o en Android 7.x, el comportamiento no cambia: la sesión termina enseguida.
2. `onHandleAssist(AssistState)` (Android 10+) y el overload viejo `onHandleAssist(Bundle, AssistStructure, AssistContent)` (Android 8–9) entregan la estructura. Con varias ventanas se lee solo la actividad con foco.
3. En un hilo de fondo (`ScreenCaptureWorker`), `AssistStructureReader` reduce la `AssistStructure` a nodos propios y `ScreenContextFlattener` (lógica pura, probada) arma un `ScreenContext(appLabel, packageName, title, webUri, text, entities, truncated, capturedAt)`:
   - orden de lectura por coordenadas absolutas: de arriba hacia abajo y, dentro de una misma fila (±12 px), de izquierda a derecha;
   - solo nodos visibles con texto, sin repetidos;
   - se excluyen campos de contraseña (tipo de entrada, pista de autocompletado o id), nodos `assistBlocked` con todo su subárbol, el propio paquete de Insto y las apps de la lista;
   - tope de 10000 caracteres: si se excede, se recorta (preferentemente en un fin de línea o palabra cercano) y se marca `truncated = true`. No se rechaza.
4. `ScreenContextBridge` (un `StateFlow` en memoria del proceso) publica el resultado con su `invocationId`. El panel lo toma con `MainViewModel.attachScreenContext`.

### El panel no se interrumpe

`attachScreenContext` es un setter propio y **no** usa `setFloatingContext` (que entra en modo texto e invalida grabación y generaciones). Solo agrega la tarjeta: el micrófono sigue escuchando, el borrador y los planes quedan como estaban. Si un pedido ya se está interpretando o transcribiendo cuando llega la pantalla, la pantalla aplica recién al siguiente pedido.

Se descartan entregas de otra invocación y las que tienen más de 15 s.

### Si no llega nada

Si la estructura llega `null` o no llega en 1,5 s (está apagado «Usar texto de la pantalla» en los ajustes del asistente predeterminado), no es un error: el panel muestra una pista con un botón que abre `Settings.ACTION_VOICE_INPUT_SETTINGS`. Si el interruptor de Insto está apagado, la app está excluida o la pantalla era Insto, no se muestra nada.

## Lo que se ve

Tarjeta `overlay_screen_context`, junto a la de texto compartido: «Mirando: <app> · <título o dominio>», tres líneas de vista previa, aviso si se recortó, botón **Quitar** y hasta 8 chips (`overlay_screen_chip`).

## Entidades locales (sin LLM)

`ScreenEntities.extract(text)` detecta, sin duplicados y con un máximo de 8 (primero teléfonos, después fechas, CBU, alias, mails y enlaces):

| Entidad | Detección | Chip |
|---|---|---|
| Teléfono | 8 a 15 dígitos, validado con `PhoneNumberUtils` y `PhoneNumbers.canonical`; se descartan montos con puntos de miles, decimales y fechas numéricas | `PhoneCommand.Dial`: abre el marcador, con las confirmaciones del ejecutor |
| Fecha y hora | `dd/mm[/aaaa]` y «5 de diciembre [de 2026]», con hora opcional («a las 18:30», «17 hs»); la fecha la valida `CalendarSelectionParser` y el evento lo arma `CalendarRequestParser` | `CalendarEvent` por el flujo de plan y confirmación. Sin hora, pide completarla |
| URL | `http(s)://…` y `www.…` | Abrir en el navegador (solo http/https) |
| Mail | dirección completa | Copiar |
| CBU / CVU | 22 dígitos con dígitos verificadores válidos, o precedidos por «CBU»/«CVU» | Copiar (marcado como sensible en Android 13+) |
| Alias | solo después de la palabra «alias» | Copiar |

Insto **escribe** en el portapapeles al copiar; **nunca lo lee**.

## Voz deíctica

`ScreenDeixis` es una compuerta pura: un pedido usa la pantalla solo si hay `ScreenContext` **y** el pedido la señala: «esto», «acá», «en pantalla», «lo que dice/aparece», «este/esta/ese/esa» antes de un sustantivo o al final («llamá a ese»), «resumime», «traducí/traducilo» (sin texto propio a traducir), «qué dice», «de qué trata». «Poné un timer», «¿cómo está el clima?» o «traducí hola al inglés» nunca llevan la pantalla. El texto compartido o seleccionado explícitamente tiene prioridad, y una elección o un plan pendiente conserva sus propias respuestas.

- «Llamá a ese», «agendá esa fecha», «abrí ese link», «copiá el alias»: con exactamente una entidad de ese tipo se usa el comando local; con varias, Insto dice cuántas hay y pide tocar el chip; sin ninguna, lo avisa.
- «Resumime esto», «traducilo», «qué dice»: el texto de la pantalla se promueve a `sourceContext` con `Source.SCREEN` **solo para ese pedido** y se reusa el envío existente (`SharedTextContext.query`, con su advertencia de no seguir órdenes del texto citado). Antes de enviar se muestra la vista previa de consulta que ya existía, ahora con el texto que sale del teléfono (`overlay_query_outgoing`). Cancelar o quitar la pantalla descarta la consulta.

## Privacidad

- El contexto vive en memoria: nunca se persiste, no se escribe en registros (`ScreenContext.toString()` no incluye el texto) y no entra en copias de seguridad. Se borra al cerrar el panel, al terminar la actividad y con el proceso.
- Lo único que se guarda son los ajustes: «Mirar la pantalla al abrir Insto» (activado por defecto) y «Apps que Insto no mira» (vacía por defecto), en Configuración → Activación → Insto mira.
- El texto sale del teléfono solo si confirmás la vista previa, y va a tu contacto de Instinct como cualquier consulta.

## Limitaciones de la fase 1

- **La pastilla flotante, el mosaico de ajustes rápidos y el widget no reciben datos del sistema**, así que ahí el panel no muestra la pantalla. Se resuelve en la fase 2.
- Android 7.x no puede ocultar la ventana de la sesión, así que ahí no se espera la pantalla.
- Depende de lo que cada app expone en su estructura: apps con `FLAG_SECURE` o vistas dibujadas a mano pueden no aportar texto. Los chips solo reconocen formatos argentinos y comunes; no hay interpretación con IA de la pantalla antes de que la confirmes.
- No se midió todavía en teléfono cuánto tarda en llegar la estructura en distintos modelos.

## Pruebas

- Lógica pura (`scripts/test-phone-core.py`): `ScreenContextFlattenerTest` (orden, filtros, recorte), `ScreenEntitiesTest` (extracción) y `ScreenDeixisTest` (compuerta y vigencia de 15 s).
- Robolectric (Gradle): `ScreenContextAttachTest` verifica que adjuntar la pantalla no interrumpe la grabación ni el borrador, que se ignoran otras invocaciones y entregas viejas, la vista previa de «resumime esto» y el pedido de tocar un chip con varios teléfonos.
