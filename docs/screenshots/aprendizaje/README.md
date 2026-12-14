# Aprendizaje (1.85.0): capturas

Robolectric 4 con gráficos nativos, SDK 36, teléfono `w411dp-h891dp-xxhdpi`, letra al 100 % (`_base`) y al 130 %
(`_font130`). Datos sembrados: un pedido con destino equivocado, uno no entendido, una corrección a Insto, una a
el agente y una estructura a ChatGPT. Ver [`docs/APRENDIZAJE.md`](../../APRENDIZAJE.md).

| Archivo | Qué muestra |
|---|---|
| `01_aprendizaje` | «Aprendizaje» (antes «Lo que no entendí») con un destino equivocado y lo que Insto entendió |
| `02_lo_aprendido` | «Lo aprendido»: acción interna, destino externo y estructura, con Editar y Borrar |
| `03_editor` | El editor «Enseñar a Insto» abierto desde un pedido que fue a ChatGPT |
| `04_pill_tag` | La pill con la etiqueta de destino (mantenerla presionada abre el menú) |

El menú de la etiqueta («Por qué fue ahí», «Corregir interpretación») es una ventana emergente que Robolectric no
dibuja: el arnés comprueba que se abre con las dos opciones, pero no hay captura. Queda para validar en un teléfono.

El arnés está en [`harness/LearningScreensCapture.kt.txt`](harness/LearningScreensCapture.kt.txt) y no forma parte de
las pruebas. Para repetirlo, copialo a `app/src/test/java/com/example/ui/screens/LearningScreensCapture.kt` y corré:

```sh
INSTO_SCREENS_OUT=/tmp/learning-screens scripts/test.sh LearningScreensCapture
```
