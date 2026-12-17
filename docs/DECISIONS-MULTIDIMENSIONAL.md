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
- Compuesto ≥ 0,5 fuera de un flujo de trabajo → la probabilidad queda limitada a 1 − compuesto.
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

## Límites

- Experimental: no hay todavía mediciones reales que justifiquen pasarla a predeterminada. Los umbrales son los de la
  clásica hasta recalibrarlos con datos (PR 4).
- Siete preguntas suman tokens de instrucción por pedido frente a una: medilo en el Laboratorio antes de usarla a diario.
- Las pruebas usan respuestas simuladas; ninguna cifra de acierto real sale de este cambio.
