# Carbon 3.1: capturas antes y después

Capturas de Insto Main y del transcriptor para el rediseño de Carbon 3.1 (1.82.0). Cada hoja muestra, de izquierda a
derecha: **antes** (main en 1.81.0), **después**, **después con letra al 130 %** y **después en un teléfono angosto
(360 dp) con letra al 130 %**.

## Cómo se hicieron

Robolectric 4.18.1 con gráficos nativos (`@GraphicsMode(NATIVE)`), SDK 36, `InicioScreen` completo con un
`MainViewModel` real y estados puestos por reflexión (el panel y el dictado). Teléfono base `w411dp-h891dp-xxhdpi`;
angosto `w360dp-h760dp-xhdpi`. El reloj de Compose avanza a mano (30 cuadros y 2,5 s) y se dibuja la ventana entera.
Perfil de movimiento: Carbon Fluid (el predeterminado).

El arnés está en [`harness/CarbonScreensCapture.kt.txt`](harness/CarbonScreensCapture.kt.txt). No forma parte de las
pruebas del repo (escribe archivos y depende de variables de entorno). Para repetirlo, copialo a
`app/src/test/java/com/example/ui/screens/CarbonScreensCapture.kt` y corré:

```sh
INSTO_SCREENS_LABEL=despues INSTO_SCREENS_OUT=/tmp/carbon-screens \
  scripts/test.sh CarbonScreensCapture CarbonScreensCaptureNarrow
```

## Estados

| Hoja | Estado |
|---|---|
| `01_main_reposo` | Main sin nada en curso |
| `02_main_contexto` | Main con un pedido por confirmar y avisos |
| `03_main_escribiendo` | Main con texto en el campo (foco) |
| `04_main_respuesta` | Main con una respuesta del teléfono (lluvia) |
| `05_main_escuchando` | Main escuchando por voz |
| `10_dictado_grabando` | Dictado escuchando, sin texto todavía |
| `11_dictado_provisional` | Texto consolidado + provisional en cursiva |
| `12_dictado_transcribiendo` | Frases pendientes de transcribir |
| `13_dictado_finalizando` | «Terminar» tocado, terminando de transcribir |
| `14_dictado_final` | Texto listo para revisar y mandar |
| `15_dictado_edicion` | Editando el texto |
| `16_dictado_ia` | «IA» trabajando el texto |
| `17_dictado_instruccion` | Escribiendo la instrucción para «IA» |
| `18_dictado_extenso` | Transcripción larga (133 palabras) |
| `19_dictado_error` | Dictado incompleto: una frase no se pudo transcribir |

## Limitaciones

- **No es un teléfono.** Robolectric dibuja con el motor nativo de Android, pero las fuentes, el suavizado y el
  contraste en una pantalla OLED real pueden variar.
- **Teclado abierto.** Robolectric no simula los insets del IME: `03_main_escribiendo` muestra el campo con foco y
  texto, no el teclado. La disposición con teclado (sin navegación ni sugerencias) está verificada en el código, no en
  una captura.
- **Movimiento.** Son cuadros quietos: las transiciones, la traza de voz con niveles reales y los perfiles Pure y
  Kinetic no se ven acá.
- En el angosto con letra grande la página de Main se desplaza bajo el compositor; es el comportamiento esperado.
