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
  de Para decidir; Instinct, propuestas y preguntas; Aprender, «Lo que no entendí» sin revisar. El ancho medido incluye
  el número. Las secciones informan sus números en `InicioBadges` después de componerse; nada se vuelve a leer del
  disco para eso, salvo el archivo chico de «Lo que no entendí».
- El detalle de Para decidir usaba un beige escrito a mano; ahora es `onSurfaceVariant`.

## Validación automatizada

La corrida final ejecutó 124 pruebas JVM y Robolectric sin fallos ni omisiones. Incluyó el traspaso de la captura y de
una consulta en vuelo, recreación, permisos de un solo uso, reclamo concurrente de audio pendiente, descarga compartida
del SMN, búsqueda, filtros, navegación a 360 dp con fuente al 130 %, deshacer y regresiones de cronómetro,
temporizadores, notificaciones, teclado y captura. Pasaron `assembleDebug` y `lintDebug`. El APK debug 1.63.0
(`versionCode 93`) verificó su firma v2 con `apksigner`.
