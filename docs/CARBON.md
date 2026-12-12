# Insto Carbon 2.0

Referencia del sistema visual y de movimiento de Insto (1.78.0). Todo vive en `ui/theme` y en dos clases de `ui`;
las pantallas solo consumen tokens. Nada de esto toca el ViewModel, el enrutamiento, los motores de transcripción, la
integración con el Dot ni la captura hacia ChatGPT.

## Materiales (`theme/Carbon.kt`)

Cinco profundidades, todas monocromas y sin sombras:

| Profundidad | Uso | Cómo se dibuja |
|---|---|---|
| Negro mate | fondo, espacio negativo | `Ink` |
| Carbono | superficies de base | `Carbon` |
| Grafito | placas (`carbonPlate`) | `Graphite` + luz superior |
| Elevada | placa interactiva (`carbonPlate(interactive = true)`) | luz superior más marcada (`LIGHT_INTERACTIVE`) + borde de contacto `Ink` abajo |
| Hundida | campos, pistas de selectores (`carbonWell`) | sombra interior superior, sin luz |

- La luz viene siempre de arriba. Lo **informativo** (respuestas, resultados, secciones de Ajustes) usa
  `LIGHT_INFORMATIONAL` y no tiene borde de contacto; lo **interactivo** (filas de AHORA, categorías de Ajustes) se
  apoya sobre el fondo con ese borde, para que se lea como algo que se toca.
- `carbonRule` reemplaza divisores: una línea de 1 dp que se desvanece en los extremos.
- `InstoCarbon.Space` (2/4/8/12/16/24/40 dp) y `InstoCarbon.choice` (12 dp) unifican espaciados y radios.
- Ningún material usa sombreadores ni grano: una lista de veinte filas no dibuja veinte shaders.

## Estados reales (`ui/CarbonActivity.kt`)

`CarbonActivity` es una **lectura** de estados que ya existen (`AssistPhase`, `FloatingMode.SENDING`, el veredicto de
`ResultCard`, `NowStrip.Kind`); no agrega estados operativos ni cambia el enrutamiento.

| Estado | De dónde sale | Forma |
|---|---|---|
| Disponible | sin fase ni resultado | nada |
| Escuchando | `LISTENING`, `RECORDING` | anillo que respira con el nivel |
| Transcribiendo | `TRANSCRIBING` | dial de 16 marcas con barrido |
| Interpretando | `THINKING` | dos arcos que giran en sentidos opuestos |
| Ejecutando en el teléfono | `EXECUTING` sin envío al agente | arco de proceso |
| Enviando a <agente> | `FloatingMode.SENDING` con «Enviando a …», o un `OUTBOX` de AHORA | anillos que suben y se abren |
| Esperando tu respuesta | `AWAITING_CONFIRMATION`, preguntas y propuestas de Inicio | contorno que respira con un punto arriba |
| Comprobando | `ResultCard.verifying` | anillo punteado que gira |
| Confirmado | veredicto `VERIFIED` | el anillo se cierra una vez |
| Sin confirmar | `NOT_OBSERVABLE`, `INDETERMINATE`, pendientes viejos | arco abierto con un punto |
| Error | `ERROR`, `NOT_ACHIEVED` | contorno de error |

Regla: **enviar no es ejecutar ni verificar**. Un pedido al agente nunca se dibuja como ejecución local, y nada se
muestra como confirmado sin veredicto `VERIFIED`. `AgentSendStatus` centraliza el texto «Enviando a …» que ya usaban
`MainViewModel` e `InstinctChatPanel` (mismo texto) para que la lectura no dependa de una copia.

Las formas están en `PillCarbon.kt` (`CarbonEdge`, alrededor del micrófono) y en `components/CarbonGlyph.kt` (glifo
de 12–18 dp para resultados, AHORA, decisiones de Inicio y la línea de estado). Los bucles corren solo mientras el
estado está en pantalla; con movimiento reducido o en Carbon Pure las formas quedan quietas.

## Perfiles de movimiento (`theme/MotionProfile.kt`)

En **Ajustes › Puesta en marcha › Apariencia** (`appearance`). Se guarda en `insto_appearance/motion_profile`.

| Perfil | Duraciones | Hundimiento al tocar | Cascadas y bucles | Resorte | Vibraciones |
|---|---|---|---|---|---|
| Carbon Pure | ×0,6 | 1 dp, 0,99 | no | sin rebote | sin selección ni arrastre |
| Carbon Fluid (predeterminado) | ×1 | 2,5 dp, 0,975 | sí | 0,85 | + selección |
| Carbon Kinetic | ×1,12 | 4 dp, 0,955 | sí | 0,62 | + selección y arrastre |

`InstoMotion.Short/Medium/Long/Stagger`, `InstoMotion.settle`, `pressSink`, `shakeOn`, `rememberCascade` y
`PillMotion` leen el perfil; las constantes `*_MS` siguen siendo los valores base. La preferencia de Android de quitar
animaciones gana siempre sobre el perfil. Las acciones reales nunca esperan a una animación: todo es interrumpible y
la mayoría se dibuja en la fase de dibujo (`graphicsLayer`, `drawBehind`).

## Interacción

- **Toque:** `InstoIndication` hunde cualquier `clickable` según el perfil (en la fase de dibujo, sin recomponer).
- **Selectores:** `CarbonSegmented` (pista hundida con un indicador elevado que se desliza) y `SettingsChoices`
  (indicador vertical que sigue a la opción). Rol de radio, 48 dp mínimos.
- **Hojas y gestos:** `PanelMotion.sheetDrag` y `swipeResist` (Inicio) agregan resistencia pasado el límite; cruzar el
  umbral de cierre o descarte vibra al entrar y al salir, y soltar antes vuelve con un resorte.
- **Números:** las insignias de la navegación inferior cambian con `RollingDigits`.
- **Vibraciones (`PhaseHaptic`):** `SEGMENT` (SEGMENT_TICK en Android 14+, CLOCK_TICK antes) y `DRAG` (DRAG_START o
  GESTURE_START), filtradas por perfil en `AssistPhases.allowed`.
