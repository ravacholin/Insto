# Gemini Decision 2: velocidad y consumo

Qué se hizo para que cada pedido gaste menos tiempo y tokens después de la clasificación de Decisions, y qué se
investigó y se dejó igual. Ninguna cifra de este documento sale de proveedores reales: las pruebas usan transporte
simulado.

## Extracción con la categoría ya elegida

Cuando Decisions ya eligió una categoría de un solo comando con parámetros (fuera de un borrador y de una secuencia),
la extracción de Gemini recibe la categoría en `ExpectedChoice`, igual que la interpretación alternativa de Groq.
`ExpectedChoice.narrowedType` es la única regla para las dos, así que sus esquemas nunca difieren:

- **Esquema:** solo el tipo de comando de esa categoría y solo `plan`/`draft`, sin destinos externos (el coordinador
  los rechazaría para una categoría conocida). La prueba exige que el pedido reducido mida menos de la mitad de
  caracteres que el del catálogo entero.
- **Salida:** `maxOutputTokens` baja de 2048 a 1024 con razonamiento mínimo. Con más razonamiento se mantiene 2048,
  porque el razonamiento comparte ese presupuesto y cortarlo terminaría en `MAX_TOKENS`.
- **Validación:** `ExpectedChoice.check` exige que todos los pasos sean de ese tipo. Otro tipo es una respuesta
  inválida (de formato), nunca otra decisión. Las aclaraciones y los rechazos pasan sin cambios.
- **Extracción en paralelo:** la que se adelanta mientras Groq verifica ya conoce la categoría y la usa. Se adelanta
  siempre que haya verificador, los parámetros no se puedan recuperar en el teléfono y el circuito de extracción esté
  sano. Si Groq niega la propuesta o el pedido se cancela, se descarta. Desde 1.91.0 no hay política adaptativa ni
  especulación de respaldo.
- El catálogo completo se serializa una sola vez (`fullSchema`), no en cada pedido.

## Recuperación local de parámetros

`ParameterRecovery` lee con el parser local cada oración del pedido antes de llamar a un modelo generativo. Solo
ahorra la llamada: nunca decide nada nuevo. Recupera un comando únicamente si se cumple todo esto:

- un solo pedido, sin borrador ni texto seleccionado o compartido;
- una oración se lee sola como un comando que la categoría elegida acepta, y todas las que se leen coinciden;
- las demás oraciones no traen números, horas, fechas, porcentajes, negaciones ni condiciones.

El comando pasa por la misma validación, la misma guarda y la misma vista previa que uno extraído, como plan. Si la
recuperación funciona, no se adelanta la extracción en paralelo.

Ejemplo: «Estoy cocinando. Poné un temporizador de 10 minutos» → temporizador de 10 minutos, sin extracción.

Los temporizadores, alarmas, volumen, apps, Spotify y medios que el parser ya entiende se recuperan así. Las
referencias temporales o contextuales («lo mismo pero a las 8») siguen yendo a la extracción: el parser no las
resuelve solo, y adivinarlas sería decidir.

## Medición por etapa

La verificación de Groq ahora es su propia etapa (`InterpretationStage.VERIFICATION`, «Verificación (Groq)» en el
Centro de salud). Antes su tiempo se restaba como trabajo local y aparecía en «Parser local». Las etapas quedan así:

- local;
- Decisions (incluye la conexión);
- verificación;
- extracción;
- respaldo.

La ejecución se mide en «Despacho». Las cifras de la JVM, las simuladas, las reales y las del dispositivo no se
mezclan: este cambio no agrega cifras reales.

## Auditoría del pipeline (sin cambios)

- **Credencial:** `GeminiDecisionsClient.ask` lee la clave una vez por pedido (PR 1), no una vez por modelo intentado.
- **Presupuesto:** cada pedido ya tiene un solo plazo global (`AiDeadline`). Cada etapa toma lo que queda
  (`ProviderStageLimit`, `AiDeadline.cap`), así que no hace falta un presupuesto nuevo.
- **HTTP:** el transporte compartido reutiliza el cliente y las conexiones. No hay sondeo periódico ni precalentamiento,
  y este cambio no los agrega.
- **Cancelación:** la extracción en paralelo se cancela cuando hay recuperación local, cuando Groq rechaza la
  verificación o cuando el pedido termina (`finally`). `CancellationException` se relanza en todas las etapas.
- **Hilo principal:** la interpretación corre en corrutinas de E/S. La recuperación local es una lectura de regex
  sobre a lo sumo unas pocas oraciones.

## Cuotas de Decision 1 y Decision 2

Según la documentación de la API de Decisions, los límites son iguales para los dos modelos (Free: 200 RPM, 50 000
TPM y 10 000 RPD) y se cuentan por proyecto y por modelo, pero la documentación aclara que **no están garantizados**.
Por eso se mantiene la regla actual: un error de cuota **no** reintenta con el otro modelo. El respaldo a Decision 1
se usa solo cuando Google rechaza el modelo mismo. Cambiarlo requeriría medir con claves reales que las cuotas son
independientes en la práctica, sin multiplicar los pedidos ni esconder un límite agotado.

## Llamadas por pedido

`AiCallLedger` registra, por cada pedido interactivo que usó IA (los últimos 30, solo en memoria), cada solicitud HTTP
con su función (`CLASSIFICATION`, `EXTRACTION`, `VERIFICATION`, `ALTERNATIVE`), proveedor, modelo, latencia, tokens y
resultado. Lo registra el transporte (`GeminiTransport`), así que cuenta exactamente lo que salió del teléfono. Desde
2026-12 el resultado distingue:

| Resultado | Cuándo | Contador |
| --- | --- | --- |
| **usada** | la etapa que la pidió devolvió su respuesta, o se esperó la extracción anticipada | `ai.call.useful` |
| **descartada** | llegó, pero no pasó la validación (JSON, esquema, política de Decisions) | `ai.call.discarded` |
| **desperdiciada** | anticipada y nunca usada, también si su respuesta llegó después de descartarla | `ai.call.wasted` |
| **cancelada** | el pedido la abandonó, antes o después de que llegara la respuesta | `ai.call.cancelled` |
| **fallida** | el proveedor falló o la rechazó | `ai.call.failed` |
| **recibida sin uso registrado** | respondió y nadie dijo qué pasó con ella (no debería quedar ninguna) | `ai.call.received` |

Antes toda respuesta recibida contaba como útil, aunque el validador la descartara. Una llamada que termina después
de cerrado su pedido (una extracción cancelada mientras estaba en vuelo) se agrega igual a ese pedido y se cuenta
cuando termina: antes se perdía. Nunca guarda textos, claves ni respuestas. El resumen por función, proveedor y modelo
aparece en Centro de salud → Llamadas a la IA. El Laboratorio (`Simulation.run`) no se cuenta.

## Pendiente

- Medir con claves reales las llamadas por pedido (`AiCallLedger`) y cuántas extracciones anticipadas se desperdician.

- Medir con claves reales la latencia y los tokens de la extracción reducida frente a la completa.
- Medir con claves reales cuántas respuestas se descartan por validación en cada función.
