# Desgrabador en Insto Main (1.86.0, botones de 1.117.0): capturas

Robolectric 4 con gráficos nativos, SDK 36. `_base` y `_font130`: teléfono `w411dp-h891dp-xxhdpi`, letra al 100 % y al
130 %. `_small` y `_small_font130`: la misma página en 360 × 640 dp. Ver
[`docs/DICTADO-Y-CUENTAS.md`](../../DICTADO-Y-CUENTAS.md#desde-la-pill-186).

| Archivo | Qué muestra |
|---|---|
| `01_pill` | La pill antes de tocar el lápiz (el arnés comprueba que el lápiz pide el traspaso y que la pill no dibuja dictado) |
| `02_main_escuchando` | Insto Main en el desgrabador, escuchando con Live (texto firme y provisional) |
| `03_main_transcripcion_larga` | Una transcripción larga terminada, con destinos, Editar e IA |
| `04_main_edicion` | Editando: el compositor se hizo a un lado; la cruz y la tilde (guardar) en el encabezado |
| `05_main_instruccion_ia` | Escribiendo una instrucción para la IA: la tilde (aplicar) en el encabezado |
| `06_main_terminado` | Un dictado corto terminado: destinos en círculos, con un nombre de asistente largo |
| `07_main_respuesta` | El juego completo: responder a alguien, cinco destinos y «Deshacer» |

**Qué no prueban:** Robolectric no dibuja el teclado de Android ni sus insets, así que estas capturas muestran la
disposición sin teclado, no que el teclado ya no tape nada. Lo verificado: por código, la página usa `imePadding` y
ningún alto fijo; por prueba automática, al editar o preguntar el compositor desaparece y «Guardar»/«Aplicar» siguen en
pantalla. El comportamiento real con el teclado queda para un teléfono (Android 15 y 16, pantalla chica, letra grande).
Con letra al 130 % en 360 dp y cinco destinos, «Mandar a…» se parte en dos renglones.

El arnés está en [`harness/DictationScreensCapture.kt.txt`](harness/DictationScreensCapture.kt.txt) y no forma parte
de las pruebas. Para repetirlo, copialo a `app/src/test/java/com/example/ui/screens/DictationScreensCapture.kt` y corré:

```sh
INSTO_SCREENS_OUT=/tmp/dictation-screens scripts/test.sh DictationScreensCapture
```
