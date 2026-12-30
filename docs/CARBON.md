# Insto Carbon 3.1

Referencia canónica del sistema visual, de movimiento y de háptica de Insto (1.82.0). Carbon no es una capa sobre las
pantallas: es la única forma de dibujar Insto. Todo vive en `ui/theme` y en `ui/components`; las pantallas consumen
roles, no valores. Nada de esto toca el ViewModel, el enrutamiento, los motores de transcripción, la integración con
el Dot, el transporte de Slack ni la verificación de resultados: es presentación.

Historia: 1.74.0 (la pill), 1.77.0 (Carbon en toda la app), 1.78.0 (Carbon 2.0: materiales, estados reales,
perfiles de movimiento), 1.81.0 (Carbon 3.0: una sola fuente de verdad, componentes de Carbon en todas las pantallas,
Carbon Alive universal y reglas que lo sostienen), 1.82.0 (Carbon 3.1: Insto Main y el transcriptor rediseñados
con esos mismos fundamentos, sin tokens ni componentes nuevos).

## Principios

Brutalismo suavizado, monocromo, austeridad editorial, instrumento de precisión. La jerarquía sale del contraste, del
espacio negativo y de la composición; nunca de un color. La pill es la expresión más concentrada de este lenguaje, no
una excepción. Consolidar antes que agregar; refinar antes que ornamentar; reutilizar antes que duplicar.

## Fundamentos (`theme/Carbon.kt`, `theme/Color.kt`, `theme/Type.kt`, `theme/Theme.kt`)

### Materiales

Cinco profundidades, todas monocromas. Cada una dice qué es la superficie:

| Profundidad | Rol | Cómo se dibuja |
|---|---|---|
| Mate (`InstoCarbon.matte`, `Ink`) | fondo y espacio negativo; la información vive acá, separada por reglas | nada |
| Carbono (`InstoCarbon.carbon`) | relleno de lo que se apoya en la página (cuerpo de una hoja) | color plano |
| Grafito (`carbonPlate`) | placa informativa: agrupa (secciones de Ajustes, resumen) | gradiente apenas visible + luz superior `LIGHT_INFORMATIONAL` |
| Elevada (`carbonPlate(interactive = true)`, `InstoCarbon.raised`) | lo que el dedo toma: una placa que se toca, una opción elegida, el indicador de un selector, la acción secundaria | luz superior `LIGHT_INTERACTIVE` + borde de contacto `Ink` abajo |
| Hundida (`carbonWell`, `InstoCarbon.well`) | campos, pistas de selectores, lecturas de instrumentos, barras de progreso | sombra bajo el labio superior, labio de luz abajo |

- La luz viene siempre de arriba. `carbonRule` reemplaza divisores y contenedores: 1 dp que se desvanece en las
  puntas (también como `HorizontalDivider` de `theme`).
- La placa de la pill (`graphiteSlab`: gradiente, grano AGSL, sombra) es solo de la pill. Las listas y los
  componentes repetidos usan `carbonPlate`/`carbonWell`: una ruta y dos pinceles por tamaño (`drawWithCache`), sin
  sombreadores ni grano, así una lista de veinte filas no dibuja veinte shaders.

### Tinta

`theme/Color.kt` es el único lugar con colores literales (`Color(0x…)`). Para el contenido, los roles semánticos de
`InstoCarbon.Content`:

| Rol | Color | Uso |
|---|---|---|
| `primary` | Paper | lo que se lee |
| `secondary` | Fog | lo que lo explica |
| `tertiary` | Ash | metadatos: horas, conteos, etiquetas de sección (≈ 6:1 sobre Ink) |
| `disabled` | Slate | controles deshabilitados |
| `signal` | Signal | solo errores, advertencias críticas y acciones destructivas |

`InicioInk` es el mismo vocabulario con los nombres de Inicio. El tema de Material (`InstoColorScheme`) proyecta la
misma escala: todos sus contenedores son grises, salvo `errorContainer`.

### Geometría

Un solo juego de radios (`InstoCarbon.Radius`), por rol. Lo que actúa es cortado; lo que contiene es redondeado:

| Rol | dp | Forma | Para |
|---|---|---|---|
| Superficie | 28 | `slab`, `dock` (solo arriba) | la pill, diálogos, hojas |
| Placa | 20 | `card` | placas sobre una página |
| Campo | 16 | `field` | campos y pozos |
| Opción | 12 | `choice` | una opción dentro de una placa, el indicador de un selector, menús, placas anidadas en la pill (28 − 16) |
| Compacto | 8 | `compact` | etiquetas, mosaicos, insignias |
| Control | 2 | `control` | botones y chips: el corte de la pill |
| Editorial | 0 | `editorialCut` | bloques y reglas de Inicio |
| Instrumento | — | `instrument` (círculo) | micrófono, diales, glifos |

`AppShapes` es la proyección de esos roles para Material (`extraSmall`/`small` = control, `medium` = opción,
`large` = placa, `extraLarge` = superficie), así un componente de Material nunca contradice uno de Insto.
`PillMetrics.CORNER`/`FIELD_CORNER`, `InicioShape` y el pozo de la pill leen estos mismos tokens; no hay copias.

### Tipografía

Dos familias: **Plus Jakarta Sans** para leer y para títulos; **JetBrains Mono** para estados, tiempos, métricas,
identificadores y datos. Roles:

| Rol | Estilo | Uso |
|---|---|---|
| Editorial | `InstoCarbon.editorial(size)` | la pregunta de la pill (30), títulos de páginas, diálogos (22), resúmenes |
| Kicker | `InstoCarbon.kicker()` | estados y etiquetas de sección en mayúsculas mono con aire |
| Dato | `InstoCarbon.datum()` | horas, conteos, ids, medidas junto al texto (tabular) |
| Cifra | `InstoCarbon.figure(size)` | instrumentos: cronómetros de AHORA (40), conteos del Centro de salud (26) |
| Contenido | `AppTypography` (`title*`, `body*`, `label*`) | todo lo demás |

`PillType.question/status` e `InicioInstrumentDigits` son alias de estos roles. El panel flotante agranda los tamaños
chicos con `overlayTypography` (nada por debajo de 13 sp). Los tamaños de `InicioDay`/`InicioDayRuler` se calculan
para encajar y son la única tipografía con medida propia.

### Espaciado

`InstoCarbon.Space`: 2 / 4 / 8 / 12 / 16 / 24 / 40 dp (`hair`, `xs`, `s`, `m`, `l`, `xl`, `section`). `InicioSpacing`
usa los mismos pasos; `InicioDensity` cierra el aire entre secciones cuando la página se llena.

## Componentes

Material sigue dando comportamiento, accesibilidad y ventanas; Carbon da la presentación. Las pantallas importan los
de Insto (`CarbonSourceRulesTest` lo controla).

| Necesidad | Componente | Dónde |
|---|---|---|
| Acción primaria | `Button` | `theme/InstoControls.kt` |
| Acción secundaria | `OutlinedButton`, `FilledTonalButton` | idem |
| Acción terciaria | `TextButton`, `IconButton` | idem |
| Confirmación riesgosa | `HoldToConfirmButton` | idem |
| Círculo con palabra, cápsula (dictado) | `CarbonSatellite`, `CarbonSatelliteAction`, `CarbonCapsule` | `screens/PillCarbon.kt` |
| Chips | `FilterChip` (es una elección), `AssistChip`, `SuggestionChip` | idem |
| Interruptor, casilla | `Switch`, `Checkbox` | idem |
| Selector | `CarbonSegmented` (pocas opciones), `SettingsChoices` (lista) | `components/` |
| Campo | `CarbonTextField` (sobre `TracedTextField`) | `components/TracedTextField.kt` |
| Diálogo | `CarbonDialog` | `theme/CarbonComponents.kt` |
| Hoja inferior | `CarbonSheet` | idem |
| Menú contextual | `DropdownMenu` + `DropdownMenuItem` | idem / `InstoControls.kt` |
| Regla | `HorizontalDivider`, `Modifier.carbonRule` | idem / `Carbon.kt` |
| Progreso medible | `CarbonProgress` | `theme/CarbonComponents.kt` |
| Estado | `CarbonStatus` (glifo + kicker + dato) | `components/CarbonStatus.kt` |
| Estado vacío | `CarbonEmptyState` | idem |
| Glifo de actividad | `CarbonGlyph` | `components/CarbonGlyph.kt` |
| Cabeceras | `SettingsTopBar`, `SettingsPageHeader`, `SettingsGroupHeader`, `SectionLabel` (Inicio) | `components/SettingsComponents.kt`, `screens/InicioParts.kt` |
| Placas y filas | `carbonPlate`, `SettingsCategory`, `SettingsSection`, `SettingsSwitch` | `theme/Carbon.kt`, `components/` |

### Jerarquía de acciones (`CarbonControls`)

- **Primaria** (`Button`): inversión selectiva, Paper con letras Ink. Una por contexto cuando una acción lidera
  (Terminar el dictado, Arreglar lo que se pueda, Reintentar un envío rechazado).
- **Secundaria** (`OutlinedButton`, `FilledTonalButton`): placa de grafito elevada, letras Paper y un filete
  Steel de 1 dp (`CarbonControls.hairline`): sin él, sobre otra placa de grafito (una tarjeta, el dictado) el botón
  desaparecía. Los `AssistChip` y `SuggestionChip` llevan el mismo filete por defecto. Un `border` explícito lo
  reemplaza.
- **Terciaria** (`TextButton`): solo las palabras.
- Todas con el corte de control (2 dp), 48 dp de toque y el hundimiento del perfil. Signal lo pasa el sitio, solo en
  una acción destructiva (Descartar un pedido) o un error.

### Campos (`CarbonTextField`)

Los parámetros del `OutlinedTextField` de Material (línea única, `isError`, `visualTransformation` para contraseñas,
ícono inicial y final, texto de ayuda, `readOnly`, `minLines`, acciones IME), en un pozo sin contorno en reposo, con la
etiqueta adentro. Al enfocarse, una línea Paper se traza alrededor (`TracedTextField`); con error queda en Signal y
TalkBack lo anuncia. Cursor Paper (Signal con error), selección Paper sobre Steel. La pill y el buscador de Ajustes
usan `TracedTextField` directamente con su propio pozo.

### Diálogos y hojas

`CarbonDialog` (misma API de ranuras que `AlertDialog`): losa de grafito de 28 dp, título editorial, texto en Fog,
acciones a la derecha (la que descarta primero). Entra desde 0,97 y unos dp abajo en `InstoMotion.Medium`; con
movimiento reducido, aparece. `CarbonSheet`: la hoja modal de Material (arrastre, scrim, atrás) como losa anclada
abajo, con la manija de la pill y la luz superior.

## Carbon Alive (`ui/CarbonActivity.kt`)

`CarbonActivity` es una **lectura** de estados que ya existen; no agrega estados operativos ni cambia el enrutamiento.

| Estado | De dónde sale | Forma |
|---|---|---|
| Disponible | nada en curso | nada |
| Escuchando | `LISTENING`, `RECORDING`; dictado escuchando | anillo que respira con el nivel |
| Transcribiendo | `TRANSCRIBING`; frases pendientes o recuperándose, dictado finalizando | dial de 16 marcas con barrido |
| Interpretando | `THINKING`; «IA» reescribiendo el dictado | dos arcos en sentidos opuestos |
| Ejecutando en el teléfono | `EXECUTING` sin envío al agente | arco de proceso |
| Enviando a <agente> | `FloatingMode.SENDING` con «Enviando a …», `OUTBOX` de AHORA, pedido en cola o enviándose | anillos que suben y se abren |
| Entregado (3.0) | pedido aceptado por Slack, hilo no legible | anillo quieto con el punto apoyado arriba |
| Esperando tu respuesta | `AWAITING_CONFIRMATION`, preguntas y propuestas | contorno que respira con un punto arriba |
| Comprobando | `ResultCard.verifying`; una prueba de salud en curso; hilo leído sin respuesta | anillo punteado que gira |
| Respuesta detectada (3.0) | mensaje del agente en el hilo del pedido | anillo con un punto al centro |
| Confirmado | veredicto `VERIFIED`; prueba de salud verificada | el anillo se cierra una vez |
| Sin confirmar | `NOT_OBSERVABLE`, `INDETERMINATE`, entrega incierta, salud sin verificar, dictado incompleto | arco abierto con un punto |
| Error | `ERROR`, `NOT_ACHIEVED`, entrega rechazada, función con problema | contorno de error |

Adaptadores puros: `of` (el panel), `ofResult`, `ofNow`, `ofDot` (`DotTrackState`), `ofHealth` (`HealthState`),
`ofDictation` (`DictationController.State`). `CarbonStatus` los muestra en el Centro de salud, el seguimiento del
Dot y el dictado; `CarbonGlyph` en resultados, AHORA y decisiones; `CarbonEdge` alrededor del micrófono de la pill.

Integridad semántica:

- **Enviado no es ejecutado** (`SENDING` nunca es `EXECUTING`); **ejecutado no es verificado** (`CONFIRMED` solo con
  veredicto `VERIFIED`).
- **Una respuesta del Dot no demuestra la tarea**: `REPLIED` nunca es `CONFIRMED` y vibra como un tic, no como éxito.
- **Lo incierto es incierto**: ni marca ni cruz.
- **Una transcripción parcial no es definitiva**: el texto provisional va en cursiva y aparte; un dictado incompleto es
  `UNCERTAIN`; un dictado terminado no dibuja éxito (no es una acción).
- «Sin problemas activos» en el Centro de salud no se dibuja como confirmado: no es lo mismo que «verificado».

Dependencia de texto conocida: el envío al agente se reconoce por el estado «Enviando a …» que escribe
`AgentSendStatus` (una función escribe, otra lee). No hay hoy un estado tipado equivalente fuera de `MainViewModel`, y
agregarlo ahí agrandaría el ViewModel; queda así, centralizado.

## Carbon Main (3.1: `InicioScreen`, `InicioDesign`, `InicioParts`, `AssistOverlayScreen` en `full`)

Insto Main es un instrumento de precisión sobre grafito mate: una cabecera de datos, un cuerpo editorial que alterna
profundidades y un compositor que es la pill estirada. Ninguna pieza nueva: son los materiales y roles de arriba.

- **Cabecera (masthead).** Una sola fila de 56 dp: la hora en `figure(24)` (mono, tabular), a su lado la fecha corta
  («DOM 13 DIC», `InicioText.mastheadDate`) y el contexto («2 EN CURSO · 1 POR DECIDIR» o «SIN PENDIENTES»,
  `InicioText.mastheadContext`, de los mismos conteos que las pestañas) en `kicker()`, y las teclas de búsqueda y
  Ajustes juntas en un pozo compacto. TalkBack lee la fecha completa y el contexto en una frase (`inicio_masthead`).
  La búsqueda sigue reemplazando la fila (`inicio_search_field`).
- **Navegación en el compositor.** Las cinco pestañas pasaron de la cabecera al compositor (`fullDock` de
  `AssistOverlayScreen`, arriba del campo): un pozo `choice` con una placa Iron que sigue a la página al dibujar (luz
  arriba, línea de contacto abajo), sin recomponer. Número en `labelSmall`, palabra que se achica hasta 9 sp antes de
  cortarse. Se oculta con el teclado arriba, con resultados de búsqueda y mientras se dicta.
- **Ritmo de profundidades.** Página mate; la leyenda de cada sección es un filete Steel con la marca Paper del índice
  y el número en `figure(15)` (`SectionLabel`, `inicio_section_rule`); AHORA en pozos `field` (instrumentos que
  miden); decisiones y la última respuesta en placas `card` interactivas (lo que se toca); el estado vacío es un pozo
  con un guion, no una tarjeta (`InicioEmpty`). Nunca dos placas seguidas sin una leyenda o un pozo entre ellas.
- **Compositor.** El estado del compositor (`ComposerState`) va en la fila de herramientas, entre las teclas y el
  micrófono, con el glifo de `CarbonActivity` cuando algo está en curso; en reposo dice «LISTO». La fila de sugerencias
  es editorial (sin chips). Sin permiso de micrófono, con error, resultado o respuesta, el espacio de estado vuelve.
- **Teclado.** El campo sigue siempre compuesto (su `FocusRequester` no se pierde); con el teclado arriba se van la
  navegación y las sugerencias, y el compositor queda en campo + herramientas.

## Carbon Dictation (3.1: `DictationCard`)

El transcriptor es un instrumento de escritura: el texto manda y todo lo demás lo sirve. En la pill vive en el
compositor; en Insto Main toma la página entera (`expanded`, `inicio_dictation_page`) sobre una placa `card` y el
compositor queda en campo + micrófono. Al terminar vuelve el contenido de Main sin perder la posición de lectura.

`DictationSurface.of(state, mode)` es una lectura pura de `DictationController.State` y del modo de la tarjeta; no
agrega estados:

| Superficie | Cuándo | Forma |
|---|---|---|
| Captura | `LISTENING` o `FINISHING` | texto en un pozo, traza de voz arriba, cabeza de escritura al final |
| Revisión | `DONE`, modo mostrar | el pozo se disuelve y el texto queda sobre la placa; destinos y barra de acciones |
| Edición | `DONE`, «Editar» | el campo vuelve a ser un pozo; tilde (guardar) primaria, cruz (cancelar) secundaria |
| Instrucción | `DONE`, «IA» | el texto se reduce a 96 dp de alto y el campo de instrucción va debajo |
| Procesando IA | `rewriting` | el texto al 45 % con una línea de luz que lo recorre (quieta con movimiento calmo) |
| Falla | sin texto y con `error` o frases fallidas | barra Signal de 2 dp y la frase de recuperación |

- **Cabeza.** Glifo de `CarbonActivity.ofDictation`, título en `kicker()`, estado en `datum()` (región viva) y conteo
  de palabras («24 PAL.», `DictationReadout.words`, plural para TalkBack) salvo en edición e instrucción.
- **Provisional y consolidado.** Lo consolidado en Paper; lo provisional (`interim`) a continuación en Ash y cursiva,
  nunca mezclado. La cabeza de escritura (un cursor de 2 dp) se dibuja con el `TextLayoutResult`, sin recomponer.
- **Lectura.** 22/19 sp con interlínea 1,5 (17 sp con fuente grande en la pill); el desplazamiento sigue al final
  solo mientras se captura; en revisión el texto no salta.
- **Voz real.** La traza es `VoiceWave` sobre `LocalFloatingLevel`: Ash en silencio, Paper cuando `hearing`. Con
  movimiento reducido, barras quietas en el nivel actual. Decorativa para TalkBack (la cabeza dice el estado).
- **Acción primaria.** Capturando: el círculo del compositor (`KineticMic`, `PrimaryRole.FINISH_DICTATION`), con el borde de
  `ofDictation`, a 80 dp y al centro; a su izquierda, `CarbonSatellite` (1.110.0, 56 dp, grafito con filete de luz) cancela y
  con texto dictado pregunta antes de descartar. Sin campo ni herramientas mientras dura (`DictationControls`). Atrás hace lo mismo, y en edición o instrucción vuelve al texto.
- **Revisión en círculos (1.117.0).** La familia de la captura sigue al terminar: los destinos son `CarbonSatelliteAction`
  (56 dp, palabra debajo, una sola fila), el primero invertido en Paper. En el pie, «Cerrar» es un `CarbonSatellite` de
  48 dp y «Deshacer», «Editar» e «IA» comparten una `CarbonCapsule` (`CapsuleAction`). En edición e instrucción, la
  cabeza lleva la cruz y la tilde. En el dictado no van `Button`, chips ni `TextButton`.
- Todos los `testTag` anteriores (`overlay_dictation_*`) se conservan; se agregan `overlay_dictation_trace`,
  `overlay_dictation_text` y `overlay_dictation_words`.

## Movimiento (`theme/Motion.kt`, `theme/MotionProfile.kt`)

En **Ajustes › Inicio y apariencia › Apariencia**. Se guarda en `insto_appearance/motion_profile`.

| Perfil | Duraciones | Hundimiento | Cascadas y bucles | Resorte | Vibraciones de acompañamiento |
|---|---|---|---|---|---|
| Carbon Pure | ×0,6 | 1 dp, 0,99 | no | sin rebote | ninguna |
| Carbon Fluid (predeterminado) | ×1 | 2,5 dp, 0,975 | sí | 0,85 | selección |
| Carbon Kinetic | ×1,12 | 4 dp, 0,955 | sí | 0,62 | selección y arrastre |

- `InstoMotion.Short/Medium/Long/Stagger`, `settle`, `pressSink`, `shakeOn`, `rememberCascade`, `PillMotion` y los
  componentes nuevos (`CarbonDialog`, pliegues del Centro de salud) leen el perfil.
- Curvas: `Emphasized` para lo que entra, `Exit` para lo que sale. Lo que aparece se revela de arriba hacia abajo
  (`expandVertically` desde arriba + fundido); lo que se va sale antes que su contenedor.
- La preferencia de Android de quitar animaciones gana siempre (`rememberReducedMotion`); `rememberCalmMotion` además
  aquieta bucles en Carbon Pure. Los bucles existen solo mientras su estado está compuesto.
- Ninguna operación real espera a una animación: todo es interrumpible y casi todo se dibuja en la fase de dibujo.

## Háptica (`PhaseHaptic`, `PhaseHapticPlayer.kt`)

Siempre por `View.playHaptic`/`playHapticNow` (respeta el ajuste del sistema y el perfil); nunca `Vibrator` ni
`LocalHapticFeedback` en la interfaz.

| Momento | Toque |
|---|---|
| Selección (selector, opción) | `SEGMENT` (desde Fluid) |
| Inicio de escucha | `TICK` |
| Cruce de umbral (atrás, descarte, cierre de hoja) | `THRESHOLD_ON` / `THRESHOLD_OFF` |
| Arrastre que toma algo | `DRAG` (Kinetic) |
| Confirmación por sostener | `TICK` a un tercio y dos tercios, `DOUBLE` al completar |
| Resultado verificado | `DOUBLE` |
| Resultado incierto, respuesta detectada | `TICK` |
| Error | `LONG` |
| Tachar o recuperar un ítem | `TOGGLE_ON` / `TOGGLE_OFF` |

`CarbonActivity.haptic` decide uno por cambio de actividad, así no hay vibraciones duplicadas.

## Accesibilidad y rendimiento

- 48 dp de toque en todo control (`MinimumTouchSize` en los envoltorios), roles semánticos (botón, radio, interruptor,
  pestaña), estados (`stateDescription`), regiones vivas educadas para estados que cambian.
- Glifos y mayúsculas decorativas fuera de TalkBack; `CarbonStatus` se lee «estado, hora».
- Contraste: Ash sobre Ink ≈ 6:1; Fog y Paper más. Signal nunca es el único indicio de un error (hay texto).
- Escalado de fuente: los selectores pasan a dos líneas, las lecturas permiten dos líneas.
- `drawWithCache` para materiales; nada de shaders por fila; bucles infinitos solo compuestos; el nivel de voz se lee
  al dibujar.

## Cómo construir una pantalla o un componente nuevo

1. Elegí la profundidad de cada superficie por su rol (mate, placa informativa, placa interactiva, pozo). Si no
   contiene controles, probablemente no necesita placa: usá espacio negativo y `carbonRule`.
2. Usá los roles de `InstoCarbon` (radio, espacio, tipografía, tinta). Ningún `RoundedCornerShape(n.dp)` ni
   `Color(0x…)` fuera de `theme/`.
3. Usá los componentes de la tabla. Si falta uno, extendé el existente antes de crear otro; si hace falta uno nuevo,
   va en `theme/CarbonComponents.kt` o `components/` y se agrega acá.
4. Una acción primaria por contexto como mucho; lo demás secundario o terciario. Signal solo para destruir o fallar.
5. Si muestra un estado operativo, pasalo por `CarbonActivity` (un adaptador puro desde el estado tipado) y
   `CarbonStatus`/`CarbonGlyph`. No inventes estados para animar.
6. Movimiento: duraciones de `InstoMotion`, curvas `Emphasized`/`Exit`, respetar movimiento reducido. Vibraciones por
   `PhaseHaptic`.
7. 48 dp, roles semánticos, estado para TalkBack, prueba con fuente grande y teclado abierto.

## Reglas y excepciones (`CarbonSourceRulesTest`, nivel informativo)

- Ningún sitio importa ni llama directo a los componentes de Material que Carbon reemplaza (`OutlinedTextField`,
  `AlertDialog`, `ModalBottomSheet`, botones, chips, `Switch`, `Checkbox`, menús, `HorizontalDivider`, `Card`,
  indicadores de progreso). Solo los archivos que construyen los de Carbon (`InstoControls.kt`,
  `CarbonComponents.kt`, `TracedTextField.kt`).
- Colores literales solo en `theme/Color.kt`.
- Radios literales solo en `theme/` y en `AssistOverlayScreen.kt` (la esquina de la pill se reduce al estirarse hacia
  Inicio, calculada desde `PillMetrics.CORNER`).
- Excepciones de presentación que no son reglas: los tamaños tipográficos calculados de `InicioDay` y
  `InicioDayRuler`; el grano y la sombra de la pill (`graphiteSlab`); `LearnChip` y los chips de la pill, que conservan
  su contorno fino para distinguirse del campo.

## Pendiente de verificar en un teléfono

Carbon 3.1 (capturas de Robolectric en [`docs/screenshots/carbon-3.1`](screenshots/carbon-3.1/README.md)): el
compositor con el teclado real arriba (Robolectric no simula los insets del IME), la placa de la navegación siguiendo
el deslizamiento entre páginas, la traza de voz con niveles reales del micrófono, la línea de luz de «IA» en los tres
perfiles y la transición de Main al dictado con TalkBack activo.

Contraste real de las placas sobre pantallas OLED con brillo bajo; el campo con etiqueta interna en Ajustes y en las
hojas con el teclado abierto; la entrada de `CarbonDialog` en Carbon Kinetic; los nuevos glifos «Entregado» y
«Respuesta detectada» a 14 dp; TalkBack en el resumen del Centro de salud.
