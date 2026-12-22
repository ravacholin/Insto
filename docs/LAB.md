# Insto Lab

Desde la 1.59.0. Convierte errores reales de interpretación y ejecución en casos reproducibles y en pruebas de
regresión. Está en **Centro de salud › Laboratorio**. Código: `app/src/main/java/com/example/lab/`; pantalla:
`ui/screens/LabSection.kt`.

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
- **Interpretación real**: «Usar IA real» abre un diálogo que nombra Gemini (Decisions y extracción) y Groq
  (verificación y respaldo) y avisa que consume cuota. Vale mientras la pantalla está abierta. Solo interpreta: una
  interpretación correcta no prueba que el teléfono lo ejecute bien.

**Circuitos propios.** Dentro de `Simulation`, `GeminiTransport` usa sus propios circuitos de cuota y
`DecisionsModels` su propia memoria de modelos rechazados (`circuitsInUse`, `availabilityInUse`). Una prueba que
agota una cuota o ve rechazado a Decision 2 nunca suspende al proveedor del panel, y una suspensión del panel nunca
decide lo que mide una prueba. Las pruebas de conexión usan el mismo aislamiento (`AiProbe`). El Laboratorio arma
Decisions como el panel (`GeminiSettings.decisionsClient()`, con el plan de Modelos de IA).

### Comparación Gemini Decision 1 / Decision 2

«Comparar Gemini Decision 1 y 2», en el Laboratorio de enrutamiento, clasifica un corpus fijo de 36 frases
rioplatenses con cada modelo, fijo y sin respaldo entre ellos. Lo hace solo después de un diálogo que dice cuántos
pedidos se envían y que consumen cuota. Informa el acierto de categoría y de destino, los ambiguos, las negaciones que
actuarían, los parámetros conservados, la distribución de confianza y de `noul`, la latencia mediana y p90 y los
pedidos HTTP extra. Solo clasifica, dentro de `Simulation.run`. «Comparar arquitecturas de Decisions» suma la variante
multidimensional (Decision 1 clásica, Decision 2 clásica y Decision 2 multidimensional) y además informa tokens,
aciertos por grupo y cambios de la política; ver [`DECISIONS-MULTIDIMENSIONAL.md`](DECISIONS-MULTIDIMENSIONAL.md). Desde el PR 4 eso está en «Comparación de arquitecturas» (prueba rápida de 30
frases o completa de 300, reanudable), junto al modo sombra; el paquete `com.example.shadow` cumple las mismas reglas
de aislamiento (`LabIsolationTest`). Ver
[`releases/migracion-gemini-decision-2.md`](releases/migracion-gemini-decision-2.md).

### Comparación de extracción (Helium y 3.5 Flash-Lite)

Centro de salud → «Comparación de extracción»: las mismas 24 frases y el mismo contexto a Gemini 3.5 Flash-Lite y a
Gemini Helium, cada uno solo y sin respaldo, con el cliente de extracción de producción. Mismas reglas de aislamiento
(`LabIsolationTest` incluye su pantalla). Ver [`MODELOS-IA.md`](MODELOS-IA.md#comparar-helium-y-35-flash-lite).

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
