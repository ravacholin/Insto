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
- **Especulación:** la extracción que se adelanta mientras Groq verifica (`PARALLEL_EXTRACTION`) ya conoce la
  categoría y la usa. La especulación de respaldo (`FALLBACK_EXTRACTION`) empieza antes de la clasificación, así que
  sigue con el catálogo entero.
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

## Prioridad

Las clasificaciones interactivas (`GeminiCoordinator.classify`) se marcan con `InteractivePriority.interactive`. Mientras
hay una en curso, el modo sombra y el Laboratorio esperan (como máximo 30 s) antes de su próxima llamada: comparten la
clave y la cuota por minuto, y un pedido que la persona espera no debe quedar detrás de un experimento. No agrega
llamadas ni cambia modelos.

## Llamadas por pedido

`AiCallLedger` registra, por cada pedido interactivo que usó IA (los últimos 30, solo en memoria), cada solicitud HTTP
con su función (`CLASSIFICATION`, `EXTRACTION`, `VERIFICATION`, `ALTERNATIVE`), proveedor, modelo, latencia, tokens y
resultado: **útil** (respondió), **fallida**, **cancelada** (se abandonó mientras esperaba) o **desperdiciada** (una
extracción anticipada que respondió y no se usó). Lo registra el transporte (`GeminiTransport`), así que cuenta
exactamente lo que salió del teléfono. Nunca guarda textos, claves ni respuestas. Los totales van a los contadores
locales (`ai.call.useful`, `ai.call.failed`, `ai.call.cancelled`, `ai.call.wasted`) y el resumen por función, proveedor y
modelo aparece en Centro de salud → Operaciones anticipadas. El Laboratorio y la sombra (`Simulation.run`) no se
cuentan.

## Pendiente

- Medir con claves reales las llamadas por pedido (`AiCallLedger`) y cuántas extracciones anticipadas se desperdician.

- Medir con claves reales la latencia y los tokens de la extracción reducida frente a la completa (Laboratorio).
- Correr `PillPipelineBenchmarkTest` antes y después en el mismo entorno. No se corrió en este cambio.
