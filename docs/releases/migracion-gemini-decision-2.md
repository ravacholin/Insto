# Migración de Gemini Decisions: `gemini-decision-1` → `gemini-decision-2`

Referencia oficial (consultada el 16/12/2026):
[Decisions API · calibration migration](https://aistudio.google.com/docs/decisions-api#calibration-migration),
[Gemini Decision 2](https://aistudio.google.com/docs/models/gemini-decision-2) y
[límites de uso](https://aistudio.google.com/docs/rate-limits).

## Qué dice Google

- Mismo endpoint (`POST https://generativelanguage.googleapis.com/v1beta/decisions`), misma clave
  (`x-goog-api-key`) y mismo esquema de pedido y respuesta: solo cambia `"model"`.
- `noul` pasa de [0,01; 0,99] a todo el intervalo [0; 1]. La confianza de `noul` sigue siendo
  `max(noul, 1 − noul)` y llega hasta 1. La confianza de una pregunta `choice` sigue siendo la probabilidad de la opción
  elegida. Lo que cambia de fórmula es la confianza de las preguntas `score`, que Insto no usa.
- Las probabilidades son distintas: Google pide recalibrar los umbrales por tipo de pregunta con ejemplos etiquetados
  del tráfico propio. No da valores.
- Mayor precisión y menor latencia según Google, al mismo precio y con los mismos límites por nivel. No hay fecha de
  retiro para `gemini-decision-1`.
- No hay un código documentado para «modelo no admitido».

## Qué cambia en Insto

- **Modelo por defecto:** `gemini-decision-2` en todos los caminos de Decisions: enrutamiento del panel, elección de
  accesos directos, prueba de conexión de Ajustes, «Probar IA» del Centro de salud y el laboratorio. Los nombres, el
  endpoint, el presupuesto y la elección de modelo están en un solo lugar: `DecisionsModels`.
- **Respaldo de compatibilidad:** se pregunta a `gemini-decision-1` solo si Google rechaza el modelo mismo. Eso es un
  404 o un 400 cuyo mensaje nombra el modelo como inexistente o no admitido (`DecisionsModels.isModelRejection`). Un 404
  sin ese mensaje es indisponibilidad del endpoint y no tiene respaldo de modelo. Tampoco lo tienen los errores de
  credencial, cuota, red, tiempo, pedido rechazado o respuesta inválida, porque otro modelo con la misma clave y el
  mismo endpoint los repetiría. Una respuesta válida nunca se vuelve a pedir, aunque su confianza sea baja.
- **Una sola clasificación:** una respuesta válida de Decision 2 es un solo pedido HTTP y decide a la vez las acciones
  locales, `workflow`, `general_query` (ChatGPT), `delegated_task` (el agente), `ambiguous` y `unsupported`. No hay
  una segunda etapa de Decisions ni tráfico en sombra.
- **Plazos:** Decision 2 y Decision 1 comparten los 4 s de Decisions (o el plazo de la etapa, si es menor). El
  respaldo recibe solo lo que queda. El plazo global de 12 s y la cancelación no cambian.
- **Memoria por modelo:** si Google rechaza Decision 2, no se le vuelve a preguntar con esa clave durante 10 minutos.
  Los pedidos van directo a Decision 1, con un solo pedido HTTP. Pasado ese tiempo, el primer pedido real hace de
  prueba. No hay sondeos ni reintentos en segundo plano. La memoria vive solo en el proceso y va aparte del circuito del
  endpoint (`GeminiTransport`). Ese circuito sigue siendo uno por cuenta: una cuota agotada en un modelo también frena
  al otro, y se respetan las ventanas y `Retry-After`.
- **Validación:** el contrato estricto es el mismo para los dos modelos. Todo número tiene que ser finito y estar en
  [0; 1], ahora incluidos los extremos que manda Decision 2. Se siguen exigiendo las categorías exactas, la suma de
  probabilidades, que la elegida sea la mayor y la coherencia entre probabilidad y confianza.

## Umbrales: sin cambios y por qué

| Umbral | Dónde | Decisión |
| --- | --- | --- |
| 0,95 (`HIGH`) | `DecisionsPolicy`: aceptar sin verificar; `noul` afirmativo | Igual |
| 0,92 | `DecisionsPolicy`: frases simples de bajo riesgo con evidencia local | Igual |
| 0,85 | `DecisionsPolicy`: verificación con Groq | Igual |
| 0,95 | `GeminiDecisionsClient.SHORTCUT_THRESHOLD`: abrir un acceso directo sin preguntar | Igual |

- Ninguno se bajó. Sin tráfico real etiquetado no hay base para moverlos. Google pide recalibrarlos con datos propios
  y no da valores.
- Siguen siendo los mismos para los dos modelos. No se agregaron umbrales por modelo porque ninguna calibración
  empírica lo justifica todavía. Si la comparación del laboratorio con la API real lo pide, el lugar es
  `DecisionsPolicy`, indexado por `DecisionsAnswer.model`.
- **Afirmación y negación:** `noul` es la probabilidad de «sí». Un «no» seguro llega con `noul ≈ 0` y confianza ≈ 1.
  `DecisionsPolicy.hasAffirmativeSafety` exige `noul ≥ 0,95` **y** confianza `≥ 0,95`, así que una prohibición
  reconocida con seguridad nunca habilita una acción. Las pruebas cubren `noul` = 0; 0,004; 0,5; 0,996 y 1.

## Comportamiento externo existente (documentado, no cambiado)

Cuando Decisions elige `general_query` o `delegated_task`, `ExternalRoutingPolicy` entrega a ChatGPT o al agente
**sin confirmación y sin umbral de confianza** (`DeliveryMode.AUTO`), como pidió el dueño (#294). Lo que protege es
`RequestSafetyPolicy`, las negaciones de destino (`DestinationCues`), `canGoExternal` (sin borrador ni pedido del
teléfono pendiente) y los chequeos del destino. Una clasificación externa de baja confianza, o con un `noul` bajo, se
entrega igual. Con las nuevas probabilidades de Decision 2 eso sigue así. Si la comparación real muestra
clasificaciones externas dudosas, cambiarlo es una decisión de producto aparte, no parte de esta migración.

## Ajustes

Ajustes → Voz e IA → Interpretación → Gemini Decisions → «Modelo de Decisions»:

- **Automático (recomendado):** Decision 2, con Decision 1 como respaldo de compatibilidad.
- **Gemini Decision 1:** vuelta atrás manual para diagnosticar, sin respaldo.

Se guarda en `gemini-decisions-model` (`noBackupFilesDir`). Sin el archivo vale Automático: las instalaciones
existentes migran solas, sin volver a cargar la clave y sin perder el interruptor ni «seguir en local». Elegir
Automático borra el archivo. El cambio se aplica al pedido siguiente, sin reiniciar. Está fuera del formato de backup,
que no cambia: al restaurar se vuelve a Automático (inventariado como transitorio). La clave sigue cifrada con el
Keystore.

## Diagnóstico

En memoria, sin texto, clave ni cuerpo del proveedor (`GeminiDiagnostics`): modelo configurado y modelo que respondió,
latencia de la última clasificación, clasificaciones lógicas y pedidos HTTP reales, cantidad de respaldos de modelo y
su último motivo, rechazos del modelo, respuestas inválidas y fallas de cuota. Se muestra en la pantalla de Gemini.

«Probar conexión de Gemini» (Ajustes) y «Probar IA» (Centro de salud) dicen qué modelo respondió. Si respondió Decision
1 como respaldo, la prueba **no** cuenta como conexión correcta con Decision 2: Ajustes lo dice con el motivo y el
Centro de salud lo marca `MODEL`. No se agregaron notificaciones ni tarjetas a la pill ni a Insto Main.

## Laboratorio: comparación Decision 1 / Decision 2

Laboratorio de enrutamiento → «Comparar Gemini Decision 1 y 2» (solo con Gemini configurado). Un diálogo dice cuántos
pedidos se envían (2 × 36 frases de prueba, no los pedidos de la persona) y que consumen cuota. Hay que autorizarlo.
Cada modelo va fijo, sin respaldo entre ellos. Solo se clasifica: no se ejecuta, no se envía, no se aprende ni se
guarda nada, y corre dentro de `Simulation.run`, así que no toca contadores, salud ni circuitos del panel.

`DecisionsModelComparison` informa la categoría y el destino correctos (Insto, ChatGPT, agente, sin destino), los
ambiguos, las negaciones que actuarían, los parámetros que conserva el registro local, la distribución de confianza y
de `noul`, la latencia mediana y p90 y los pedidos HTTP extra. El corpus tiene 36 frases rioplatenses: paráfrasis de
`gemini-es-corpus.json`, consultas y tareas de las pruebas de enrutamiento, y ambiguos, negaciones y condiciones
sintéticos.

## Pendiente de evaluar con la API real

Nada de lo siguiente se probó contra Google en este cambio. El entorno de desarrollo no tiene clave y las pruebas usan
respuestas simuladas.

1. Que `gemini-decision-2` responda con la clave del dueño y el esquema actual, y su latencia real (mediana y p90)
   comparada con Decision 1. Usar la comparación del laboratorio o
   `INSTO_GEMINI_LIVE=1 GEMINI_API_KEY=… GROQ_API_KEY=… scripts/test.sh GeminiCorpusTest`.
2. La distribución real de probabilidades de Decision 2 frente a 0,85, 0,92 y 0,95 (y 0,95 en accesos directos):
   cuántos pedidos legítimos pasan de `ACCEPT` a `VERIFY` o `RETAIN` y al revés. Solo con esos datos se puede decidir un
   umbral por modelo.
3. El texto real de error de Google para un modelo no admitido. El reconocimiento sigue el formato habitual de la API
   de Gemini (`models/… is not found …`, `… not supported …`). Si Google usa otro, el respaldo no se activa y la falla
   queda como siempre (Groq o decisión manual): es un modo seguro, no una ejecución indebida.
