# Inicio 2.0

## Punto de partida

Base revisada: `5154123880aced7bd66f60edc99a63dc6e5387b8`. El #232 unificó Inicio y la pill en la sesión del proceso.
El #233 consolidó el inicio del cronómetro al nombrarlo. El #234 agregó continuidad al rotar y al pasar de una ventana
a la otra, listas perezosas, navegación a la fila encontrada y deshacer en Notas. Al verificar el repositorio, #234 era
el PR más reciente. [#232](https://github.com/ravacholin/Insto/pull/232) · [#233](https://github.com/ravacholin/Insto/pull/233)
· [#234](https://github.com/ravacholin/Insto/pull/234)

## Rendimiento y arquitectura

- Inicio dibuja el compositor de `AssistSurface` con la misma sesión de la pill. Las pestañas observan los valores que
  usan, como la disponibilidad de acciones, los pendientes y los ejemplos. Los segundos se componen en AHORA.
- HOY actualiza la lectura local, el pronóstico de hoy y el de mañana de forma independiente. Las lecturas de calendario
  y reloj siguen eventos del sistema y del proceso. Se conservan datos del mismo día y ubicación cuando falla una
  actualización. Los pronósticos tienen actualización manual y vencen a los 30 min mientras HOY está visible.
- El servicio meteorológico comparte la descarga oficial por localidad, que ya incluye más de un día. Cada ventana
  conserva sus plazos. La última consulta que deja de esperar cancela la descarga en curso. La caché del servicio
  conserva su límite y sus claves de localidad.
- Bitácora y accesos rápidos se publican desde el controlador existente. Los botones vuelven a leer el comando guardado
  antes de ejecutarlo. Notas, escenas, rutinas y órdenes leen del mismo almacén que sus demás puntos de entrada.
- La búsqueda indexa los textos locales en segundo plano y actualiza los grupos según los flujos de sus almacenes.
  Ordena por coincidencia exacta, prefijo y relevancia por palabra. Acepta un cambio por palabra de cuatro letras o más,
  incluida la transposición de dos letras contiguas.

### Medición local de búsqueda

Temurin 21.0.9, Linux x86-64, AMD EPYC 9V74. Se comparó el filtro local de `main` con la implementación de
`InicioSearchIndex`, sobre tres grupos de 80 entradas generadas y 12 consultas en español. Se alternaron ocho bloques
de 60 consultas de cada variante tras 180 consultas de calentamiento. Ambos recorridos devolvieron hasta ocho filas por
grupo. Se midieron la normalización y el filtrado, con construcción del índice medida aparte.

| Búsqueda local | Muestras | p50 por consulta | p95 por consulta |
| --- | ---: | ---: | ---: |
| `main` | 480 | 407,35 µs | 724,03 µs |
| Inicio 2.0 | 480 | 38,69 µs | 67,55 µs |

La primera construcción del índice tomó 43,78 ms en ese proceso. Estas cifras corresponden al algoritmo en JVM.
`HOME_OPEN` requiere Android. La ejecución en la nube tenía ADB instalado y la lista de dispositivos estaba vacía.

### Medición de apertura y perfiles

En el mismo teléfono, instalá los APK de la base y del cambio, con la misma configuración y datos. Registrá como mínimo
20 aperturas frías desde el launcher, 20 aperturas con el proceso vivo y 20 traspasos desde la pill por versión. Sacá
p50 y p95 por escenario. En cada lote, guardá la métrica «Apertura de Inicio» en Centro de salud o extraé las muestras
`home_open` de `no_backup/voice-latency.json` con `adb shell run-as` en una variante debug. La métrica toma el lapso
desde `onCreate` hasta el primer pre-dibujo. Para los traspasos a una instancia existente que entran por
`onNewIntent`, usá una traza de frames que mida también la transición completa.

Se evaluó agregar generación de Baseline Profiles y Macrobenchmark. Insto ya incorpora ProfileInstaller. Se mantiene
la configuración habitual de Gradle porque el punto de partida requiere una medición comparable en un Android físico.
La evaluación en dispositivo contempla `StartupTimingMetric`, `FrameTimingMetric` y un recorrido que abra Inicio,
cambie de pestaña, busque y vuelva a la pill. El módulo de benchmark puede ejecutarse aparte del job habitual, con una
variante perfilable y medición con y sin el perfil derivado de esos recorridos.

## Robustez y regresiones

Cada dueño tiene su propio estado visible y la actividad recreada reclama su ID dentro del plazo de la sesión.
Los permisos conservan un único token de resultado por dueño y generación. Una devolución tardía de Android tras matar
el proceso no recupera el pedido anterior. El borrador de texto de Inicio se restaura cuando la sesión requerida está
libre. Los pedidos demorados reclaman la fila antes de volver a pasar por el camino de ejecución existente. Al guardar uno
con audio, se limpia el almacén antes de crear la copia para que quede disponible junto con el registro.

Los descartes de Para decidir respetan las expiraciones del dueño de cada pendiente. Un deshacer se aplica sobre los
datos actuales y se rechaza si el cambio posterior entra en conflicto. Las respuestas recuperables viven solo en
memoria de la sesión. Se excluyen los borradores de envío y las respuestas a contenido compartido.

## Estética y UX

HOY reserva líneas para los datos a medida que llegan y muestra procedencia y publicación del pronóstico en el detalle.
AHORA usa los dígitos monoespaciados, el progreso de los temporizadores y los mismos controles de la pill. Para decidir
muestra cada pendiente como fila propia. Los filtros de Bitácora proyectan el historial y el diario existentes. Los
favoritos se derivan de los accesos fijados. Las opciones de fila permiten volver a ejecutar, revisar, editar o eliminar
según la acción.

La validación en teléfono incluye el área táctil, TalkBack, texto al 130 % y 200 %, apertura del teclado de la pill,
rotación con el micrófono activo, vuelta desde pantalla bloqueada, cronómetro y temporizador con sus notificaciones,
movimiento reducido y captura compartida. También conviene comprobar un fallo de red con pronóstico anterior y un
cambio de permiso del calendario mientras Inicio está abierto.

### 1.64.0: Inicio aprovecha la pantalla completa

La estética no cambia: negro, escala de grises de `theme/Color.kt`, Signal solo para grabar y errores, Plus Jakarta
Sans para leer y JetBrains Mono para rótulos y dígitos. Todo movimiento usa `InstoMotion` y, con movimiento reducido,
los cambios son directos. La pill y el compositor compartido (`AssistSurface`) no cambian.

- **HOY es la portada.** «Jueves 10» en `headlineMedium` y, a la derecha, la temperatura actual en JetBrains Mono a
  tamaño `displaySmall` con `RollingDigits`. La temperatura sale de la misma consulta que «¿qué temperatura hace?»
  (`WEATHER_TEMPERATURE`), leída como los pronósticos: primero el dato guardado y cada 30 minutos mientras Inicio está
  abierto. Si es un dato viejo (guardado o con falla de la fuente) se pinta en `onSurfaceVariant`. Su ancho («00°»)
  queda reservado mientras carga. «Clima de hoy» actualiza también la temperatura.
- **Barra superior.** La hora en mono (`labelLarge` con JetBrains Mono, `onSurfaceVariant`), actualizada en cada cambio
  de minuto sin sondeo por segundo (`rememberMinuteClock`); TalkBack lee «Insto, son las HH:mm». La primera pestaña se
  llama «Hoy»; el enum sigue siendo `INICIO`, así que no cambian los testTags, `tabRequest` ni la búsqueda.
- **Lo vacío no se muestra.** AHORA aparece solo con algo en curso (hueco mientras carga, línea si falla). Rutinas dice
  una sola línea si no hay nada y no muestra «ESCENAS» sin escenas. Cómo crear rutinas y escenas pasó a Aprender ›
  «PARA EMPEZAR», que aparece solo mientras falta alguna de las dos.
- **Conteos.** `SectionLabel` acepta un `InicioText.Count`: «PARA DECIDIR · 3», «AHORA · 2», «BITÁCORA · 24 HOY»,
  «NOTAS Y LISTAS · 5», «PREGUNTAS · 1». Sin número en 0 o si no se sabe; TalkBack lee «Para decidir, 3 pendientes».
- **Actualizar tirando.** Desaparecen los botones de actualizar de los rótulos. Cada página del pager va en un
  `PullToRefreshBox` con indicador propio: una raya de 1 dp en `onSurface` debajo de las pestañas que crece al tirar y
  barre mientras actualiza (quieta y completa con movimiento reducido). Cada sección registra en `InicioRows.onRefresh`
  exactamente lo que hacía su botón, y la página expone la acción «Actualizar» para TalkBack. Aprender no tenía botón y
  no se puede tirar. Las actualizaciones son las mismas de antes y no avisan cuando terminan: la raya barre 0,9 s y los
  datos se acomodan en sus lugares al llegar.
- **Filtros de Bitácora** en una línea de palabras (`InicioWords`, la misma pieza que las pestañas: medir, subrayar,
  desplazar hasta la activa y `scrollFade` horizontal). Conservan `inicio_log_*`.
- **Rutinas y escenas.** Toda la fila ejecuta, con ▶ en mono. Si es sensible (`ConfirmHoldPolicy`) se mantiene apretada
  y el relleno Paper de `HoldToConfirmButton` cruza toda la fila («⏵ mantener»). El toque largo abre las opciones.
  *Decisión:* en una fila sensible, apretar es la confirmación, así que un toque corto abre las opciones; TalkBack la
  ejecuta con su acción (como el botón de mantener) y ofrece «Opciones de…». Deshabilitada: 40 % y sin respuesta.
- **Para decidir.** La primera acción que no es «Descartar» va como botón relleno Paper con texto Ink
  (`shapes.small`); el resto, texto en `onSurfaceVariant`. Se desliza a la izquierda para descartar, sobre una franja
  Graphite que dice «Descartar», y queda «Descartado · Deshacer» durante 5 s. *Decisión:* solo se deslizan las filas
  cuyo descarte tiene inversa (los descartes locales de `DecisionDismissals`: no verificadas y «mañana sin alarma»; el
  deshacer saca la marca del archivo). Las preguntas y propuestas de Instinct y el pedido sin conexión no se deslizan:
  su «Descartar» sigue como botón y como acción de TalkBack. Es lo más seguro: un gesto que no se puede deshacer no
  borra nada.
- **Instinct.** Una línea de estado en mono arriba («● timbre activo · órdenes activadas · última hace 4 min») abre los
  niveles de autonomía; el punto es `onSurface` si el timbre está activo, Ash si no y Signal solo cuando el timbre está
  encendido pero no se puede usar. Las preguntas se responden solo en Para decidir; acá una fila «1 pregunta esperando ·
  Ver en Hoy» lleva a esa fila y la resalta (con `destination`). Las horas son relativas (`InicioText.relative`) y el
  transporte va abreviado en mono.
- **Carga con huecos.** `InicioPlaceholder` dibuja barras quietas Iron/Steel, cada una en una franja del alto de línea
  del estilo que reemplaza, y `InicioReveal` las cambia por el texto con un fundido de `InstoMotion.Short`. TalkBack lee
  «Cargando». Los errores siguen como texto.
- **Menús propios.** `InicioOptionsSheet` (Graphite, la esquina de la hoja del reloj, filas de 56 dp, Eliminar en
  Signal) reemplaza los menús desplegables de Rutinas y de la Bitácora. `RecentActionsRow` arma sus opciones como
  `MenuOption` y solo Inicio las abre en la hoja; la pill conserva su menú.
- **Encabezado compacto.** Cuando la portada sale de vista en Hoy, aparece una línea fija de 32 dp bajo las pestañas
  («Jue 10 · 28° · 2 en curso») con fundido y 8 dp de desplazamiento; tocarla vuelve arriba. Su visibilidad sale de un
  `derivedStateOf` sobre el primer ítem visible. El área táctil es de 48 dp.
- **Pestañas con número.** El punto de 2 dp se reemplaza por el número en `labelSmall` mono como superíndice: Hoy, lo
  de Para decidir; Instinct, propuestas y preguntas; Aprender, «Aprendizaje» (antes «Lo que no entendí») sin revisar. El ancho medido incluye
  el número. Las secciones informan sus números en `InicioBadges` después de componerse; nada se vuelve a leer del
  disco para eso, salvo el archivo chico de «Aprendizaje».
- El detalle de Para decidir usaba un beige escrito a mano; ahora es `onSurfaceVariant`.

### 1.65.0: Inicio editorial

Más editorial, minimalista y un poco brutalista, estrictamente monocromo: solo la escala de `theme/Color.kt` (Ink a
Paper) y Signal para grabar y para errores. Sin colores ni fuentes nuevas. Es solo presentación: no cambian la lógica,
los datos, las lecturas, la sesión, los permisos, los testTags ni el enum `InicioTab`. La pill, el panel flotante,
`AssistSurface`, `AssistOverlayScreen` y el compositor no cambian. Lo compartido con la pill tiene un parámetro con
valor por defecto igual a lo de antes (`inicio = false` en `RecentActionsQuickRows`, `RecentActionsRow` y
`RecentActionsDay`; `number = null` en `SectionLabel`; `empty = null` en `MissedRequestsSection`).

- **Tres grises (`InicioInk`, en `InicioParts.kt`).** Paper para el contenido, Fog para lo secundario (detalle de
  rutinas y decisiones, líneas de clima, lo que era `SettingsDescription`, que en Inicio pasa a ser
  `InicioDescription`) y Ash solo para metadatos (horas, conteos, transporte, rótulos). Ash sobre Ink da ≈ 6:1, así
  que cumple 4,5:1 también en `labelSmall`; no hizo falta subirlo a Fog. Steel dibuja los filetes de sección e Iron
  separa las filas planas. `Theme.kt` no cambia: es un objeto de Inicio, no un esquema nuevo.
- **Ritmo (`InicioSpacing`).** inline 4, compact 8, row 12 y section 40 dp, más `gutter` (8 dp que se suman a los 16
  del panel: margen de 24 dp) y `hours` (la columna de 48 dp). El margen se aplica en el contenido de `fullHeader` y
  `fullContent` (barra, pestañas, búsqueda, `contentPadding` de cada lista y la línea compacta), no en
  `AssistOverlayScreen`. *Decisión:* `InicioRows` distingue `section(...)` (abre una sección: 40 dp arriba) de `row(...)`
  (va dentro: 12 dp debajo si `gap`, nada si la fila siguiente abre otra sección). Así entre secciones hay siempre 40
  dp y nunca 40 + 12.
- **Rótulos numerados.** Con `number`, `SectionLabel` es un filete de 1 dp en Steel de lado a lado de la columna, 12 dp
  de aire y «02 — PARA DECIDIR · 3» en `labelMedium` mono, Ash. El número lo da `InicioRows.section` contando solo las
  secciones que se muestran en la pestaña (`InicioText.sectionNumbers`): sin AHORA, Para decidir es 01. TalkBack lee
  `InicioText.spokenLabel` («Para decidir, 3 pendientes»), sin el número. En la hoja de opciones y en la búsqueda el
  rótulo sigue como antes.
- **Filetes que se dibujan.** `InicioList` calcula para cada fila el mismo retardo de la cascada
  (`Cascade.delayFor`) y lo pasa con `LocalInicioRuleDelay`; el filete crece de izquierda a derecha en
  `InstoMotion.Medium` con `Emphasized` desde ese retardo. Solo cuando la fila se revela por primera vez en esa
  cascada: al recomponer o volver de un scroll, la fila no se revela y el filete aparece completo. Lo mismo con
  movimiento reducido o pasado el octavo elemento.
- **Sin cajas.** En la variante `inicio`, los accesos rápidos son una línea de palabras en mono subrayadas en Steel
  (`FlowRow`, 48 dp de toque; el toque largo abre «Desfijar» en la hoja de Inicio). Las filas de la Bitácora, las
  órdenes, las rutinas y Para decidir son planas, separadas por un filete de 1 dp en Iron (`inicioHairline`). Las cajas
  quedan para el compositor, la respuesta activa (`AnswerCard` del detalle del día) y el aviso de timbre silenciado,
  que es una alerta. Para decidir conserva su botón principal relleno Paper; el resto es texto.
- **Hora colgante (`InicioTimedRow`).** Una columna fija de 48 dp con la hora en `labelMedium` mono, Ash, alineada por
  línea base con la primera línea del texto (`bodyMedium`, Paper) y su metadato (`labelSmall`, Ash). Si la hora no
  entra en 6 caracteres («ayer 18:05», «hace 12 min») se parte en el primer espacio en dos líneas
  (`InicioText.hangingLines`); la columna no se ensancha. Las horas son las de antes (`group.time` en la Bitácora,
  `InicioText.relative` en las órdenes). TalkBack lee la fila como un nodo: texto, hora, estado
  (`InicioText.logRow`); los botones quedan aparte.
- **Sin íconos de Material.** `ui/theme/InstoGlyphs.kt` dibuja en `Canvas` lupa, engranaje simplificado (un cuadrado
  con cuatro muescas), cruz, «más» y ↗, en una grilla de 20 dp con trazo de 1,5 dp, `StrokeCap.Butt` y uniones a
  inglete. Conservan los contentDescription y testTags. Los estados son texto en mono (`InicioText.statusMark`):
  «OK», «↗ ENVIADO», «FALLÓ» en Signal, «SIN VERIFICAR»; «···» reemplaza a MoreVert con 48 dp; «FIJADA», «+ 3
  ejecuciones» y «− ocultar». *Verificado contra el archivo de la fuente:* JetBrains Mono tiene ↓, ·, —, −, × y +,
  pero no ↗, ⌕ ni ⚙; por eso ↗ y los íconos se dibujan.
- **Manija «↓ PANEL».** `labelSmall` mono, Ash, centrada, con el mismo área de 48 dp, el mismo gesto, `onClickLabel` y
  `inicio_collapse_handle`. La flecha baja hasta 4 dp en proporción a `dragProgress` (`PanelMotion.DRAG_PREVIEW` es la
  constante que ya limitaba la vista previa), leída en la fase de layout. Con movimiento reducido no hay vista previa
  y queda quieta.
- **Portada.** «JUEVES · DICIEMBRE» (`InicioText.dayKicker`, `labelMedium`, Fog, oculto para TalkBack), el número del
  día en `displayLarge` Paper como heading con «Jueves 10 de diciembre» (`InicioText.spokenDate`), y la temperatura en
  `headlineMedium` mono con `RollingDigits`, alineada por línea base. Conserva el ancho «00°», el gris cuando el dato es
  viejo y su lectura. `dayTitle` y `compactLine` siguen igual.
- **Regla de 24 horas (`InicioDayScale`, `DayRule`).** Base de 1 dp en Steel, marca por hora y más alta cada 6 con
  «00 06 12 18»; el ahora en Paper, los eventos con hora como segmentos de 3 dp en Fog, la alarma (si suena hoy) y los
  temporizadores como muescas. *Decisión:* `NowRuler` mide desde «ahora» con una escala que cambia según lo que corre,
  así que no sirve para un día fijo; `InicioDayScale` usa la misma convención (fracciones 0..1) sobre el día local
  real, de medianoche a medianoche (23 o 25 horas en un cambio de hora). Los eventos de todo el día no se dibujan
  (taparían la regla) pero se cuentan. Lee lo que ya tienen HOY (`DayView.sources`: agenda y próxima alarma de
  `DayBriefingSources`) y AHORA (los temporizadores de `assistant.now`); se redibuja con `rememberMinuteClock`. Sin
  permiso de calendario solo se ve el resto. Alto fijo de 40 dp: los rótulos crecen con la fuente hasta 13 dp y el
  resumen va a TalkBack como un solo nodo.
- **Lluvia por hora (`DayRain`).** *Decisión:* `SmnWeatherReply` suma `hours`, que solo llena `hourlyRain` con las horas
  de la misma descarga de Open-Meteo en caché (`backupResult`, 30 minutos) que ya usan la línea de lluvia y los
  extras del pronóstico. Inicio la pide como los pronósticos: `WEATHER_RAIN` con `hourly` por `DeviceWeatherQueries`, en
  `rememberForecast` con el intervalo de 30 minutos. No hay otra llamada de red. Si alguna hora de hoy es lluviosa
  (`HourlyRain.wet`), se dibujan barritas alineadas con la regla, de alto proporcional a la probabilidad (o a los mm
  si falta) y rellenas con el tramado ordenado de `theme/Dither.kt` (`bayer4`, la misma matriz que el shader) en Fog
  sobre Ink. Sin lluvia, nada. TalkBack: «Lluvia probable entre las 15 y las 18».
- **Vacíos tipográficos (`InicioEmpty`).** «—» en `displaySmall` Steel y la frase en `bodySmall` Fog, a la izquierda:
  Notas (nuevo «Todavía no hay notas ni listas.»), Rutinas, Órdenes, Aprendizaje (por el parámetro `empty`) y
  Bitácora vacía. Los errores siguen como texto en su color.

## 1.66.0, Insto Main

Solo `PanelLayout.FULL`; la pill y el panel flotante no cambian. Todo lo nuevo de diseño vive en
`InicioDesign.kt` (tokens), `InicioNow.kt` (AHORA) e `InicioAgenda.kt` (lo que abre el día).

- **Accionable (`InicioLinks`, `MainViewModel.runInicioAction`).** Cada toque es un `InfoAction` tipado armado con datos
  que HOY y AHORA ya tienen: `OpenEvent` por id real (el mismo `openCalendarEvent` de las tarjetas, con su espera de
  desbloqueo y su tarjeta «Se lo pasé a la app»), `Run(ClockList(true))` para las alarmas del Reloj,
  `Run(Platform(CALENDAR_AGENDA))` para el calendario, `Run(OpenApp(SMN))` (`InfoActions.weatherApp`) para el clima y
  `ShowReminders`. *Decisión:* `runInfoAction` exige que la acción la ofrezca la tarjeta en pantalla; `runInicioAction`
  no, porque Inicio la arma de su propio dato y solo admite esas órdenes de apertura (nada de borradores ni texto). No
  corre mientras se envía un pedido. El temporizador y el cronómetro abren la hoja del reloj
  (`ClockSheetActivity.intent`), como su notificación.
- **«Lo próximo» (`InicioAgenda.build`).** Eventos de hoy que no terminaron (todo el día primero, con la convención UTC
  de Android) y la próxima alarma si suena dentro de 24 h, hasta 3 (2 en actividad). La alarma nunca queda afuera por
  eventos más tarde. La regla resuelve un toque con `InicioAgenda.pointed` (alarma a ≤ 24 dp, si no el evento debajo o
  el más cercano, si no el calendario); TalkBack tiene un `onClick` «Abrir el calendario» en su nodo.
- **Tokens.** `InicioShape` (0, 2 y 8 dp), `InicioInverse` (Paper con Ink, una superficie invertida a la vez),
  `LocalInicioGutter` (`inicioGutterFor`: 0/8/16 dp sobre los 16 del panel → 16/24/32), `inicioDayNumberSize`
  (88 → 110 sp entre 320 y 600 dp; la escala de fuente lo agranda hasta 1,15× y se divide de vuelta para que el
  sistema no lo multiplique otra vez) e `InicioInstrumentDigits` (mono 40 sp).
- **AHORA (`InicioNowPanel`).** Reemplaza a `NowStripView(flat = true)` solo en Main. Cada instrumento tiene su
  `rememberSecondClock`, que corre solo si el temporizador o el cronómetro corren; lo leen únicamente sus dígitos
  (`InstrumentDigits`) y su línea de progreso (al dibujar), así que la sección, HOY y la lista no recomponen por
  segundo. Los controles son los de `runNowItem`. El progreso por pasos de rutinas no existe en `NowStrip` y no se
  inventó.
- **Navegación inferior (`InicioBottomNav`).** Mismos `testTag` (`inicio_tab_*`), rol `Tab`, `selected` y conteos que
  `InicioWords`; la línea sigue al `HorizontalPager` leyendo `currentPageOffsetFraction` al dibujar. Va al pie de
  `fullContent`, sobre el compositor, y no se compone con el teclado abierto (`WindowInsets.ime`). Con menos de
  360 dp o fuente > 150 % se ocultan los números.
- **Compositor (`InicioComposerLine`, `ComposerState`).** Una línea de 20 dp sobre el campo, solo en `FULL`, derivada de
  `assistPhase` más texto y foco: ningún estado nuevo en la sesión. La onda lee el nivel de `LocalFloatingLevel` al
  dibujar, en barras tramadas con `bayer4`; con movimiento reducido es una línea quieta. «HECHO» se invierte 600 ms.
  Región viva cortés para TalkBack. El micrófono sigue siendo el botón primario Paper del panel.
- **Consulta.** En `FULL`, con una respuesta o resultado en pantalla, el bloque transitorio llega al 70 % del alto (nunca
  menos de 360 dp). Depende de lo que se muestra, no del teclado ni de la escritura.
- **Notas y biblioteca.** `NoteLine` sin «Editar/Borrar» repetidos: un «···» abre `InicioOptionsSheet` y hay acciones
  de TalkBack. `NamedRun` es un módulo (nombre en `titleLarge`, «3 ACCIONES», ▶ o «⏵ mantener», 112 dp) en filas de
  `InicioText.libraryColumns` columnas; cada fila lleva como alias las claves `routine:`/`scene:` de sus módulos, así
  la búsqueda sigue llegando.
- **Bitácora.** `InicioText.statusGlyph`: ● hecho, ✕ falló, ◌ sin verificar; ↗ sigue dibujado. Junto a la palabra,
  nunca solo el color.
- **Previews.** `app/src/debug/.../InicioPreviews.kt` (debug, donde está `ui-tooling`): pantalla estrecha, texto al
  200 %, actividades simultáneas, navegación, estados del compositor (escribiendo, error, movimiento reducido) y
  respuesta extensa.

## Validación automatizada

La corrida final ejecutó 124 pruebas JVM y Robolectric sin fallos ni omisiones. Incluyó el traspaso de la captura y de
una consulta en vuelo, recreación, permisos de un solo uso, reclamo concurrente de audio pendiente, descarga compartida
del SMN, búsqueda, filtros, navegación a 360 dp con fuente al 130 %, deshacer y regresiones de cronómetro,
temporizadores, notificaciones, teclado y captura. Pasaron `assembleDebug` y `lintDebug`. El APK debug 1.63.0
(`versionCode 93`) verificó su firma v2 con `apksigner`.

## 1.78.0, Insto Carbon 2.0

Ver [`docs/CARBON.md`](../CARBON.md) para materiales, estados y perfiles. En Inicio:

- **Encabezado progresivo.** `InicioTopBar.headerProgress` (0 → 1 en los primeros 160 dp de desplazamiento, 1 en las
  otras pestañas) pasa el reloj de tinta secundaria a primaria y lo agranda hasta 1,125× desde la izquierda. Se lee al
  dibujar: el desplazamiento no recompone la barra.
- **Densidad adaptable (`InicioDensity`).** Hasta 10 filas, 40 dp entre secciones y 12 entre filas; hasta 18, 32 dp;
  más, 24 y 8 dp.
- **Reordenamiento animado.** Las filas de `InicioList` usan `animateItem` (aparece en `Medium`, se acomoda con
  `InstoMotion.settle`, se va en `Short`); las claves son las mismas, así que la posición de lectura se conserva cuando
  llegan actualizaciones. Sin animación con movimiento reducido.
- **Estado en las filas.** AHORA y las decisiones muestran su `CarbonActivity` (enviando, esperando, sin confirmar).
- **Descartar con gesto.** El deslizamiento resiste pasado el 55 % del ancho, vibra al cruzar el 40 % y el fondo
  «Descartar» se invierte a Paper; la acción de TalkBack «Descartar» sigue igual.
- **Compositor.** La línea superior del dock se ilumina con el foco del teclado o una confirmación pendiente y muestra
  un barrido mientras hay actividad. No cambia el manejo del teclado ni los insets.
