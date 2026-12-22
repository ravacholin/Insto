# Decisions multidimensional (experimental)

Ajustes → Voz e IA → Modelos de IA → «Arquitectura de Decisions» elige cómo pregunta Insto a Gemini Decisions:

- **Clásica** (predeterminada): la pregunta única de siempre (`choice` de categoría, más `noul` de pedido sin
  condición). Sin cambios de comportamiento.
- **Multidimensional experimental**: un solo pedido HTTP con siete preguntas independientes y una política
  determinista en Kotlin que combina las respuestas.

El cambio vale para el próximo pedido, sin reiniciar: viaja en `AiModelConfig` (y en el respaldo) y se lee por pedido
desde `AiModelCenter.requestConfig()`, igual que los modelos. Con Solo local no se envía nada, se elija la que se elija.

## Esquema `md-1` (`DecisionsDimensions`)

| Clave | Tipo | Qué pregunta |
|---|---|---|
| `destination` | choice | insto, chatgpt, doto, ambiguous, unsupported |
| `intent` | choice | categoría del catálogo local (sin destinos externos) u `other` |
| `request` | noul | ¿pide algo para ahora? |
| `prohibition` | noul | ¿lo último que pide es que **no** se haga algo? |
| `condition` | noul | ¿depende de una condición que todavía no se cumplió? |
| `compound` | noul | ¿hay dos o más acciones distintas? |
| `context` | noul | ¿necesita saber a qué refiere «esto», «eso», «lo»? |

Decisions evalúa cada pregunta sin ver las otras: cada instrucción es completa por sí misma y ninguna supone la
respuesta de otra. La entrada se factura una vez por pedido; cada pregunta suma solo sus propias instrucciones y
criterios. El esquema está versionado (`VERSION`): cambiar una clave, un criterio o una instrucción cambia la versión,
porque las probabilidades de Decision 2 se mueven un poco cuando cambian las preguntas vecinas y la calibración vale
para un esquema concreto.

**Descartada:** `has_parameters`. Los parámetros los extrae la etapa estructurada con el esquema de la categoría
elegida; una probabilidad de «tiene parámetros» no cambiaba ninguna decisión y costaba tokens en cada pedido.

**Lectura estricta:** la respuesta tiene que traer exactamente esas claves, cada `choice` con probabilidades para
todos sus criterios que sumen 1 y cuyo máximo sea el elegido, y cada `noul` con la confianza coherente con su valor.
Cualquier desvío es una respuesta inválida (formato), no una decisión.

## Política (`MultidimensionalPolicy`)

Combina las respuestas en una `SemanticDecision` común, de modo que lo que sigue (umbrales 0,85/0,92/0,95,
`SemanticCommandGuard`, verificación, `RequestSafetyPolicy`, destinos explícitos de `DestinationCues`, correcciones
aprendidas) es igual en ambas arquitecturas. La política solo puede volver una decisión **más cuidadosa**:

- Referencia sin resolver (sin contexto y `context` ≥ 0,5) → `ambiguous`.
- `chatgpt` → consulta general; `doto` → tarea delegada (si no es una prohibición).
- `insto` con `intent = other` → `unsupported`.
- Prohibición ≥ 0,5 o condición ≥ 0,5 sobre una acción de Insto → `unsupported`: Insto no programa disparadores ni
  ejecuta lo que se le pidió no hacer.
- `doto` con una acción del teléfono (`intent` ≠ `other`, ≥ 0,5) y condición ≥ 0,5 → `unsupported`. La pregunta de
  destino tiende a mandar «si llueve, prendé la linterna» al agente porque «vigila un hecho futuro», pero el agente no
  puede ejecutar después una acción del teléfono. Una tarea propia del agente con condición («cuando llegue a casa,
  revisá mis correos») sigue yendo al agente, que espera y la hace.
- Compuesto ≥ 0,5 con destino teléfono ≥ 0,9 → `workflow` («prendé la linterna y subí el volumen»), con
  probabilidad mín(destino, intención, compuesto): la pregunta de intención nombra solo la última acción. Como
  `workflow` es de riesgo, cualquier duda de contexto, condición o prohibición la lleva a confirmación.
- Compuesto ≥ 0,5 con un destino menos seguro (una acción y una consulta, una tarea…) → la probabilidad queda
  limitada a 1 − compuesto.
- Probabilidad = mín(destino, intención); «sin condición» = mín(pedido, 1 − prohibición, 1 − condición).
- Acciones de riesgo (mensajes, llamadas, archivos, calendario, flujos…) con cualquier señal de prohibición, condición
  o contexto ≥ 0,05 → «sin condición» ≤ 0,5, o sea siempre verificación o confirmación.

Cada regla aplicada queda como nota (`DecisionsAnswer.notes`) y en el Laboratorio («cambios de la política»).

Casos cubiertos por pruebas: «No prendas la linterna», «No sé cómo prender la linterna», «Prendé la linterna, no,
mejor apagala», «Explicame por qué no funciona la linterna», «Si se corta la luz, prendé la linterna», «No lo mandes a
Doto, mandalo a ChatGPT».

## Laboratorio

«Comparar arquitecturas de Decisions» clasifica el corpus con tres variantes fijas, sin respaldo entre ellas: Decision 1
clásica, Decision 2 clásica y Decision 2 multidimensional. Siempre dentro de `Simulation.run`: no ejecuta nada, no
toca circuitos, aprendizaje ni métricas. Informa además pedidos HTTP, tokens (del objeto `usage`), aciertos por grupo
y cuántas veces cambió algo la política.

## Comparación de arquitecturas

En Ajustes → Agente y ChatGPT → Enrutamiento automático → Laboratorio de enrutamiento, «Comparación de arquitecturas» ofrece:

- **Prueba rápida** (30 frases: 3 de cada grupo, de las dos mitades).
- **Prueba completa** (300 frases).

Las dos comparan Decision 2 clásica con Decision 2 multidimensional, y Decision 1 clásica si se activa «Incluir
Decision 1». Antes de enviar nada, un diálogo dice cuántos pedidos se mandan, a qué modelos y que consumen cuota.

`ArchitectureComparison` guarda cada respuesta en `architecture-run.json` (`noBackupFilesDir`), con números y nunca
frases. Así, **Cancelar** conserva lo respondido y **Reanudar** pide solo lo que falta. Una corrida guardada con otras
variantes o un archivo roto no se reanuda. Todo corre dentro de `Simulation.run`.

### Cuota, esperas y pausa

El plan gratis de Decisions permite unos 50 000 tokens por minuto **por modelo**, y cada clasificación usa unos
2 600–2 900. La clásica y la multidimensional comparten Decision 2, así que cada frase le cuesta unos 5 000 tokens.
Sin freno, la cuota se agotaba a las ~9 frases y el resto quedaba anotado como error sin haber llegado a Google.
Por eso:

- **Ritmo:** cada modelo va por debajo de `TOKENS_PER_MINUTE` (40 000 en el último minuto, con los tokens que informó
  Google). Las variantes de un mismo modelo comparten ese cupo. La prueba rápida tarda unos minutos y la completa,
  cerca de una hora.
- **Solo se anota lo que dice algo de la frase:** respuesta inválida, pedido rechazado o bloqueo de seguridad quedan
  como error de esa frase, con su causa. Cuota agotada, pedidos suspendidos, red, servicio o demora nunca se anotan:
  la corrida espera (`Retry-After`, como mínimo un minuto ante una cuota) y repite la misma frase. Después de
  `MAX_WAITS` esperas seguidas, o ante un problema de clave, queda **en pausa** (`Paused`) sin perder nada.
- **Suspensión por modelo:** `GeminiDecisionsClient` le pasa el modelo a `GeminiTransport`, así una cuota agotada de
  Decision 2 suspende solo Decision 2 y no Decision 1.
- **Pantalla encendida** mientras corre, porque con la pantalla apagada Android puede cortar la red.
- **Frases falladas:** para cada variante, el informe dice cuántas veces se activó cada regla de la política
  multidimensional y cuántas de esas respuestas quedaron mal. Después lista cada frase del corpus con categoría
  equivocada: la esperada, la obtenida, las reglas y las dimensiones que respondió el modelo. Son frases de prueba, nunca
  pedidos reales; el progreso guarda solo las etiquetas fijas de las reglas y los números.
- **Informe:** desglosa los errores por causa. Si una variante tiene menos del 90 % de respuestas válidas
  (`MIN_ANSWERED`), dice «datos insuficientes» y no evalúa los criterios de aceptación.
- Una corrida guardada por la versión anterior (`v: 1`) solo se conserva si no tiene errores, porque esa versión
  anotaba como error la cuota y la suspensión.

### Corpus (`ArchitectureCorpus`)

300 frases rioplatenses: 30 por cada uno de los diez grupos (acción del teléfono, consulta, tarea delegada, ambiguo,
negación, condición no admitida, consulta o tarea con condición, reformulación, compuesto, referencia al contexto).
Se arman con plantillas fijas, así que cada resultado esperado está decidido antes de preguntarle a un modelo.

Cada grupo se divide en dos mitades alternadas que nunca se mezclan:

- **Calibración**: solo de ahí salen las recomendaciones de umbrales.
- **Validación**: solo con ella se juzgan los criterios de aceptación.

Una tarea o consulta con condición va al agente o a ChatGPT; solo una acción del teléfono con condición es
`unsupported`. Las descripciones de las dos arquitecturas lo dicen así desde que la prueba completa mostró que
«hipótesis o condición» en `unsupported` mandaba ahí «cuando llueva, revisá mis correos».

## Modo sombra

Apagado por defecto. Al activarlo, un diálogo explica qué se envía (el mismo texto que ya recibió Decisions), cuántas
llamadas extra hace como máximo y cómo pararlo. Los valores predeterminados son:

- 25 % de los pedidos elegibles (opciones: 10, 25, 50 y 100 %);
- como máximo 30 comparaciones por día (10, 30, 60 o 100);
- 20 000 tokens por día (5 000, 20 000 o 50 000);
- 3 días (1, 3 o 7). Al cumplirse el plazo se apaga solo.

`GeminiCoordinator` ofrece cada clasificación clásica a `ShadowDecisions.offer`. Ese llamado no suspende ni lanza
errores. La comparación (`ShadowRunner`):

- espera a que termine la etapa del pedido principal (`Job.invokeOnCompletion`), así que nunca lo demora;
- corre en su propio ámbito;
- pide solo la clasificación multidimensional (Decision 2 fija, sin respaldo, sin extracción ni verificación);
- corre dentro de `Simulation.run`, así que no toca circuitos, aprendizaje, contadores ni métricas del panel;
- no ejecuta ni entrega nada.

**Cuándo no compara** (`ShadowGate`, en este orden):

- el modo está apagado o venció;
- es un Laboratorio o una simulación;
- está activo Solo local;
- la arquitectura en uso ya es la multidimensional;
- el pedido se canceló;
- no hay conexión;
- se llegó al límite diario de comparaciones o de tokens;
- el contenido es sensible (`ShadowSensitivity`: claves, números largos, correos, mensajes y contactos, dinero,
  salud, texto compartido o con contexto);
- el pedido quedó fuera de la muestra.

El límite diario se cuenta antes de la llamada, bajo un candado, para que dos pedidos simultáneos no lo excedan.

### Límites de ejecución

- **Reserva de presupuesto:** cada comparación reserva una comparación y los tokens estimados (el máximo observado, o
  1 500 si todavía no hay datos) antes de lanzar. Al terminar se liquida con los tokens reales; si no llegó a llamar
  (cancelada antes, apagada, borrada), la reserva se devuelve.
- **Una a la vez:** con una comparación en curso, la siguiente se salta (`otra comparación en curso`).
- **Fuera del recorrido principal:** la decisión, la reserva y el disco corren en el ámbito propio de la sombra, no en
  el hilo del pedido.
- **Prioridad interactiva:** antes de llamar, espera a que no haya una clasificación interactiva en curso
  (`InteractivePriority`, como máximo 30 s). El Laboratorio hace lo mismo antes de cada frase.
- **Borrar y apagar:** «Borrar» sube una generación del almacén y cancela lo que esté en curso; un resultado tardío de
  la generación anterior no se registra ni toca el uso del día. Apagar el modo cancela lo que esté en curso.
- **Medianoche:** una comparación que empezó un día se liquida en ese día; nunca suma al siguiente.
- **Modelo por lado:** cada registro guarda el modelo y la arquitectura de cada lado (la clásica, el modelo que
  respondió; si no lo informa, el configurado). El informe separa los pares con **el mismo modelo** (solo cambia la
  arquitectura) de los pares con **modelos distintos** (cambian modelo y arquitectura a la vez): Decision 1 clásica
  frente a Decision 2 multidimensional no se presenta como una comparación de arquitectura sola.
- La sombra nunca ejecuta ni modifica el resultado del pedido.

### Revisión e informe

Las diferencias se pueden marcar como acierto de la clásica, de la multidimensional, de ambas o de ninguna. La
revisión queda solo en el teléfono (`shadow-records.json`, como máximo 500 registros y 30 días). El texto de una
diferencia se guarda solo si se activa «Guardar el texto de las diferencias». «Borrar» elimina los registros y el uso
del día.

El informe (`ShadowReport`) son **datos reales** y nunca se mezcla con los del Laboratorio. Se puede copiar, compartir
o exportar en JSON o CSV. Por defecto no lleva ningún pedido. Nunca lleva credenciales, porque no se registran. En el
CSV, las celdas van entre comillas y se neutralizan las fórmulas.

## Calibración de umbrales

`ThresholdCalibration` recomienda umbrales por fuente (Laboratorio o modo sombra, nunca mezcladas), modelo, esquema,
evaluación (categoría o «sin condición»), destino y riesgo:

- **Umbrales actuales:** 0,92, o 0,95 con riesgo alto o en «sin condición».
- **Precisión objetivo:** 0,97, o 0,99 con riesgo alto o en «sin condición».
- **Recomendación:** el umbral más bajo que alcanza la precisión objetivo con al menos 10 respuestas aceptadas.
- **Pocos datos:** con menos de 40 muestras en un grupo, el umbral no se mueve.
- **Todos los destinos juntos:** `DecisionsPolicy` no tiene umbrales por destino, y el corpus tiene pocas frases de
  ChatGPT y del agente (unas 20–25 por variante en la mitad de calibración). Por eso cada grupo se calcula también con
  todos los destinos juntos, y ese es el que decidiría un cambio. Un destino aparece aparte en el informe solo si junta
  40 muestras; los demás se resumen en una línea.

**Nada cambia solo**: la recomendación es texto en el informe.

## Criterios de aceptación (fijados antes de medir)

La multidimensional solo podría dejar de ser experimental si, frente a la clásica, con el mismo modelo y sobre la
mitad de validación, cumple todo esto:

- acierta el destino al menos igual;
- no produce más negaciones que actuarían;
- reconoce al menos los mismos ambiguos;
- sus errores no superan los de la clásica en más de 1 punto;
- usa como mucho el doble de tokens;
- suma como mucho 300 ms al p90.

Además hacen falta **al menos 100 diferencias reales revisadas**, con tantos aciertos de la multidimensional como de
la clásica. Aun así, es solo una recomendación: el ajuste no cambia solo.

## Límites

- Experimental: no hay todavía mediciones reales que justifiquen pasarla a predeterminada. Los umbrales son los de la
  clásica hasta que la calibración tenga datos suficientes.
- Siete preguntas suman tokens de instrucción por pedido frente a una: medilo en el Laboratorio antes de usarla a diario.
- Las pruebas usan respuestas simuladas; ninguna cifra de acierto real sale de este cambio.
