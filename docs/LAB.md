# Insto Lab

Desde la 1.59.0. Convierte errores reales de interpretación y ejecución en casos reproducibles y en pruebas de
regresión. Está en **Centro de salud › Laboratorio**. Código: `app/src/main/java/com/example/lab/`; pantalla:
`ui/screens/LabSection.kt`.

## Lluvia (1.118.0; evidencia y exportación desde 1.119.0; comparación de a pares desde 1.123.0)

**Centro de salud › Laboratorio › Lluvia** es aparte del Lab de frases: no comparte código, casos ni exportación (`ui/screens/RainLabSection.kt`,
`phone/nowcast/NowcastShadow.kt`). Reproduce los episodios grabados en el teléfono con la regla actual y las cinco en sombra, y con otros umbrales.
No consulta ni notifica, y la misma secuencia da siempre el mismo resultado.

- **Ritmo:** compara 10 y 20 minutos. Solo se pueden quitar consultas a lo grabado, no inventar otras más frecuentes; la pantalla lo dice.
- **Quién dice si llovió** (`Evidence`, 1.119.0), en este orden: la persona; la estación del SMN más cercana, con su distancia; Rainbow, solo como
  estimación; sin evidencia suficiente. Cada resultado va en su renglón y no se suman. La estación informa por hora: dice si llovió, no en qué minuto.
  Que llovió y cuándo empezó son dos evidencias con su fuente (`Rain.by` y `Rain.start`, 1.123.0). Nadie sabe el minuto: la persona confirma la
  lluvia, la estación da una hora entera y Rainbow, su primera consulta con lluvia. Esa estimación sirve para separar una lluvia de otra, y la
  «anticipación estimada» se muestra solo para las lluvias que nada más que Rainbow marcó. No decide nada.
- **Una respuesta o una hora de estación confirma una sola lluvia** (1.123.0), la más cercana.
- **Uno a uno:** cada aviso va con una sola lluvia y cada lluvia con un solo aviso, el más cercano. Otro aviso de la misma lluvia es «de más».
- **Mismos episodios, misma vara** (1.123.0): la regla actual también se reproduce, en vez de leer los avisos que dio. Cuentan los avisos decididos,
  llegaran o no: un canal bloqueado no dice nada de la regla. La reproducción usa los umbrales de fábrica, sin los avisos solo por radar.
- **Radar sin consultar:** un episodio en el que alguna consulta salteó el radar a propósito (todos los tranquilos hasta la 1.118.0, o con conexión
  medida) no juzga a «Células», «Solo radar» ni «Radar con vecinos».
- **Radar con vecinos** (1.121.0): igual que «Solo radar», pero donde los edificios tapan el lugar mira los píxeles más cercanos. En un episodio grabado antes
  no hay segunda lectura y da lo mismo que «Solo radar». El diagnóstico exportado lleva esa lectura en `neighbors`. **No verificado** con lluvia real.
- **Límite:** la estación se consulta solo cuando el registro espera un resultado. Un aviso que solo habría dado una regla en sombra suele quedar
  estimado con Rainbow o sin evidencia, y no entra en el criterio: los falsos avisos de esas reglas pueden ser más de los que se ven confirmados.
- **Criterio para proponer una regla:** al menos 30 lluvias confirmadas por la persona o la estación (1.119.0), medidas con las dos reglas sobre los mismos episodios; 10 puntos
  más de cobertura sin perder más de 3 de precisión, o al revés; y que no avise más de 2 minutos más tarde. Eso se mide de a pares (1.123.0): para cada lluvia confirmada que
  anunciaron las dos, la diferencia entre las horas de sus avisos, y su mediana. Hacen falta 5, o todas las que anunció la actual si son menos; si no, el resultado es
  indeterminado. Una lluvia que anunció una sola cuenta para la cobertura. Si la actual no anunció ninguna, deciden cobertura y precisión; sin avisos
  de la actual con resultado, la otra tiene que acertar más veces de las que falla. Con menos casos
  dice «faltan N lluvias». La versión 4 de las reglas en sombra (1.123.0) empieza a contar de cero; los episodios guardados se siguen leyendo. Son criterios del dueño, y llegar a ellos no cambia nada solo.
- **Exportar diagnóstico** (1.119.0, `NowcastExport`) arma un JSON, muestra qué lleva y cómo empieza, y abre la hoja de compartir. Sin claves,
  coordenadas, nombres de lugares ni fechas: cada radar es una letra y los horarios son segundos desde el comienzo de cada episodio. Lleva las versiones
  de Insto y de las reglas. Se comparte como archivo porque puede superar lo que Android deja pasar como texto.
- **Borrar las grabaciones** elimina todo lo grabado y el último archivo exportado.
- **Formato 3 del diagnóstico exportado** (1.124.0): suma `radars` (por radar, con letra: antigüedad del último cuadro, demoras de publicación, disponibilidad, fallas, códigos HTTP,
  bytes y omisiones, en días contados desde el último) y `androidDelays` (segundos de demora de cada ejecución). Los episodios no cambian.
- **Formato 4 del diagnóstico exportado** (1.125.0): el botón está siempre, también sin episodios, sin lluvias, con todo fallido o con archivos dañados. Suma
  `runs` (cada ejecución de 7 días: hace cuánto, quién puso la alarma, demoras, lugar usado como «teléfono» o «habitual», cada fuente con su duración, resultado y causa, guardado, fin y estado del teléfono),
  `status` (el resumen del Centro de salud), `unread` y `damagedRecordings` (lo que no se pudo leer). `androidDelays` pasa a llamarse `delays`, porque la demora no siempre es de Android.
  En `runs`, `ago`, `dataAge` y las claves con «delays» van en segundos; el resto, en milisegundos.

## Captura

- **«Caso»** en «Lo que no entendí» (Frases aprendidas), en «Guardar desde el historial» del Laboratorio y desde
  «Probar una frase» («Era correcto» / «Estaba mal»).
- **Captura automática**: apagada por defecto. Encendida, guarda los pedidos que «Lo que no entendí» admite (mismo filtro
  de privacidad: nada compartido, dictado, citado ni enviado a Instinct).
- Tipos (`LabKind`): no comprendida, transcripción incorrecta, intención equivocada, rechazada por validación, enviada a
  Instinct sin necesidad, fallida, incierta, mal ejecutada, corrección manual y resultado correcto a proteger. Una
  corrección de transcripción cambia la frase que se reproduce (`correctedText`), nunca la intención; un caso de
  ejecución (fallida, incierta, mal ejecutada) se reproduce comparando la interpretación, y la pantalla lo aclara.

El Lab lee de `MissedRequestStore` y `PanelHistory`; no tiene bitácora propia. Guarda solo los casos elegidos, en
`lab-cases.json` (noBackupFilesDir, escritura atómica de `DurableFiles`, máximo 200, retención de 30, 90 o 365 días;
lo vencido se borra en la próxima lectura). Nunca guarda credenciales, claves, tokens, audio, capturas ni
notificaciones. El texto original, solo con «Guardar la frase original» encendido.

## Simulación segura

`LabSimulator` pasa la frase por la interpretación real (`PhoneCommandParser`, `HybridPhoneRouter`, `GeminiCoordinator`
con `SemanticCommandGuard`, la regla de confirmación, el chequeo de planes de `WorkflowRunner` y la política de
verificación de Assurance) y **se detiene antes de ejecutar**. Recibe solo los `fun interface` de los proveedores y un
reloj: ni `Context`, ni `PhoneActionExecutor`, accesibilidad, Spotify, Omniremote, Instinct, frases o patrones
aprendidos, hábitos ni memorias. `LabIsolationTest` falla si el paquete o la pantalla empiezan a usarlos.

- **Determinista** (por defecto): sin red. Si el caso trae respuestas simuladas (`providers`), se usan; si no, ninguna
  IA: lo que necesitaría un modelo termina sin él.
- **Interpretación real**: usa el camino elegido en Modelos de IA («IA primero» o «Clásica»). «Usar IA real» abre un
  diálogo que nombra Gemini (interpretación) y Groq (respaldo y verificación) y avisa que consume cuota. Vale mientras la pantalla está abierta. Solo interpreta: una
  interpretación correcta no prueba que el teléfono lo ejecute bien.

**Circuitos propios.** Dentro de `Simulation`, `GeminiTransport` usa sus propios circuitos de cuota y
`DecisionsModels` su propia memoria de modelos rechazados (`circuitsInUse`, `availabilityInUse`). Una prueba que
agota una cuota o ve rechazado a Decision 2 nunca suspende al proveedor del panel, y una suspensión del panel nunca
decide lo que mide una prueba. Las pruebas de conexión usan el mismo aislamiento (`AiProbe`). El Laboratorio arma
Decisions como el panel (`GeminiSettings.decisionsClient()`, con el plan de Modelos de IA).

Las comparaciones de modelos y arquitecturas de Decisions, la de extracción (Helium y 3.5 Flash-Lite) y el modo sombra
se retiraron en 1.91.0: ya habían dado su respuesta. Quedan los casos guardados y el Laboratorio de enrutamiento.

### Evaluar el corpus con IA real (1.99.0)

El corpus versionado está en `app/src/main/assets/lab/interpretation-corpus.json`: las 130 frases de
`gemini-es-corpus.json`, los 6 casos de `lab-cases.json`, 21 frases que fallaban y, desde la 1.102.0, 30 de destino (13
tareas para el Dot, 13 consultas para ChatGPT y 4 que deben preguntar) y, desde la 1.106.0, 17 de clima, horas y eventos, 3 de lluvia desde la 1.111.0 y 25 de eventos de todo el día y recordatorios desde la 1.114.0: 232 en total. Cada una trae su reloj, su zona y los
resultados correctos (`act` con sus comandos, `ask`, `reject` o `external`; vale cualquiera de los listados).

**«Evaluar el corpus con IA real»** cuenta primero cuántas frases no cierra el teléfono, muestra cuántas llamadas hará como
mínimo por cada camino y pide confirmación. Después corre «IA primero» y «Clásica», una frase por vez. No ejecuta nada y se
cancela en cualquier momento. Muestra aciertos, fallas, fallas técnicas aparte y p50/p95 de cada camino.

**Sigue al salir de la pantalla (1.104.0).** Su único dueño es `LabCorpusEvaluation`, con la vida del proceso y sin servicio:
Android puede interrumpirla. Nunca hay dos a la vez.

- Cada frase terminada se agrega a `lab-corpus-run.jsonl`, en `noBackupFilesDir`: solo frases del corpus y sus resultados.
- «Continuar» pide las que faltan, con su propia estimación y confirmación. Exige la misma versión de Insto, el mismo corpus
  (SHA-256) y la misma configuración de modelos (`LabRealProviders.configuration`: perfil, modelos, razonamiento y qué
  proveedores tienen clave, nunca la clave). La frase que estaba en curso se vuelve a pedir.
- Si los modelos cambian a mitad de camino, se detiene y descarta la frase en curso.
- El informe separa **primer intento** (el primer proveedor solo; «sin resolver» si hizo falta otro o falló una llamada),
  **tras el respaldo** y **tras los reintentos del Laboratorio**. El tiempo real y las esperas por cuota van aparte.

- Una llamada sin respuesta es una falla técnica, no un error de lectura; el informe lista «proveedor: motivo × veces» (1.99.1).
- Deja 4 s entre frases que consultan a un modelo y, si el proveedor limita, espera 30 s y repite hasta dos veces. Corre como
  simulación: no afecta los circuitos ni el Centro de salud.
- Se comparan los comandos por valor: mayúsculas, acentos y un conector inicial («que llego tarde») no cuentan.
- `LabPanelGrammars` agrega lo que el panel lee antes de interpretar (notas y recordatorios), con los mismos analizadores.
- Los tiempos incluyen las frases que resuelve el teléfono: comparan caminos, no proveedores.
- `LabCorpusTest` corre el mismo corpus con respuestas simuladas. No mide la precisión de ningún modelo.

**Destino y pregunta (1.102.0).** Un resultado `external` puede indicar `destination` (`dot` o `chatgpt`) y `delivery` (`auto`,
sale solo; `ask`, espera en la tarjeta). Se compara solo lo que el caso indica: los que no traen esos datos se leen como antes.

- Un destino correcto que pregunta sin deber es un error. El informe lo cuenta entre los que están mal y aparte: «preguntó de más: N».
- Lo que sale solo pasa además por el control real del teléfono bloqueado (`OutboundGate`) en una sesión inventada, sin mandar
  nada. Si saliera, es un error: «salió con el teléfono bloqueado: N». Que cada salida del panel use ese control lo prueba
  `LockedPanelFlowTest`, no el Laboratorio.
- Las dos mezclas («Bajá el volumen y revisá mis correos») aceptan preguntar o rechazar, que es lo que hace «Clásica».

Para sumar una frase, agregá una entrada al JSON con un `id` nuevo.

### Casos de enrutamiento (1.85.0)

El Laboratorio de enrutamiento (Ajustes → Agente y ChatGPT → Enrutamiento automático, ver
[`ENRUTAMIENTO-SEMANTICO.md`](ENRUTAMIENTO-SEMANTICO.md)) guarda acá, solo cuando se lo pide, un caso con el destino
esperado (primera etapa `laboratorio de enrutamiento`). Guardarlo no enseña nada. Su analizador, `RoutingLab`, vive en
este paquete con las mismas reglas de aislamiento: lee lo aprendido solo a través de `SimulationReadings`, armadas
fuera del paquete.

## Comparación y estados

Se compara la decisión semántica (`LabDecision`: acción local, con confirmación, consulta, Instinct, rechazo,
aclaración, falla de proveedor) y los comandos normalizados por `PhoneCommandCodec` (orden de campos indistinto), nunca
el texto de la tarjeta. Estados: pendiente, reproducido, no reproducido, corregido, regresión, sin resultado esperado.
**Corregido** pide dos reproducciones seguidas que coincidan: una sola no alcanza. Un caso corregido o protegido que
vuelve a fallar es **regresión**. Cada corrida guarda versión, modo, etapas y latencia.

## Formato del JSON exportado

Una lista con la forma de `app/src/test/resources/gemini-es-corpus.json`, más un objeto `lab` opcional:

```json
[
  {
    "group": "local",
    "text": "prendé la linterna",
    "expected": [{"type": "torch", "enabled": true}],
    "lab": {
      "version": 1,
      "id": "a1b2c3d4e5f60718",
      "insto": "1.59.0",
      "kind": "WRONG_INTENT",
      "origin": "VOICE",
      "decision": "LOCAL",
      "observed": {"decision": "INSTINCT", "commands": []},
      "observedResult": "verificada: Linterna",
      "heard": "prende la lin terna",
      "now": 1794916800000,
      "providers": {"choice": "torch_on", "score": 0.99, "extraction": [{"type": "torch", "enabled": true}], "verified": true},
      "reasons": ["NOT_UNDERSTOOD"],
      "status": "REPRODUCED",
      "lastRun": {"insto": "1.59.0", "matched": false}
    }
  }
]
```

- `group`: `local` (acción o consulta), `query` (Instinct) o `negative` (rechazo o aclaración), como el corpus.
- `expected`: los comandos esperados con `PhoneCommandCodec`; falta cuando lo esperado no es una acción.
- `lab.decision`: la decisión esperada (`LabDecision`); sin ella, se deduce del `group`.
- `lab.now`: el reloj fijo de la reproducción (milisegundos; por defecto el de `GeminiCorpusTest.now()`).
- `lab.providers`: respuestas simuladas de Decisions (`choice`, `score`), de la extracción (`extraction`) y de la
  verificación (`verified`). Sin este campo, la reproducción no usa ninguna IA.
- `lab.version`: versión del formato. Una entrada de una versión más nueva se ignora sola; una dañada también.

La anonimización (encendida por defecto en la vista previa) reemplaza contactos, números de teléfono y lugares por
«Contacto N», «1100000000» y «Lugar N», igual en el texto y en los comandos, para que el caso siga reproduciéndose.

## Agregar un caso como prueba

1. Laboratorio › el caso › **Exportar** (o **Exportar** todos), revisar la vista previa y compartir.
2. Pasar el JSON a Codex o Claude Code con el pedido de arreglo.
3. El arreglo agrega la entrada a `app/src/test/resources/lab-cases.json`, con su `expected` y `lab.decision`
   correctos. `LabCasesTest` (JVM, bloqueante, sin Robolectric) reproduce cada entrada sin efectos y falla si alguna ya
   no se cumple. No hace falta escribir una prueba nueva.

Para correrla en local: `scripts/test.sh LabCasesTest`.
