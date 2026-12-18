# Aprendizaje bidireccional de intenciones y destinos (1.85.0)

Insto puede equivocarse de dos maneras: no entender un pedido o entenderlo mal (otra acción, ChatGPT cuando era el
Dot, el Dot cuando era una orden del teléfono). Desde 1.85.0 las dos se corrigen en el mismo lugar y con el mismo
editor, y la corrección guardada se aplica la próxima vez antes de la lectura que se equivocó. No hay una tercera base
de datos, otro enrutador, embeddings, RAG ni llamadas nuevas a la IA.

## Dónde se ve

- **«Aprendizaje»** (antes «Lo que no entendí»), en el mismo lugar: IA › Frases aprendidas e Inicio › Aprender.
  Guarda, con la misma opción, retención (7 días), deduplicación, límite y filtros de privacidad de antes:
  - pedidos **no entendidos** o con la aclaración cancelada (como hasta ahora);
  - pedidos con **destino equivocado** (`MISROUTED`): la persona eligió otro destino en la tarjeta o dijo «eso era
    para ChatGPT»;
  - pedidos con **acción equivocada** (`WRONG_ACTION`): la persona abrió «Corregir interpretación» sobre una acción
    del teléfono y canceló sin guardar.
  Cada fila muestra el texto, lo que Insto entendió («Se mandó a ChatGPT», «Insto: Linterna encendida»), el motivo,
  cuántas veces, la hora, «Enseñar» e «Ignorar». Un error técnico (sin red, proveedor caído) se marca aparte: no es un
  error de comprensión. Nada se guarda si la opción está apagada; negaciones, condiciones, citas, mensajes, dictado y
  texto compartido nunca se guardan.
- **«Lo aprendido»**, debajo, en la misma pantalla: las correcciones y los destinos aprendidos, agrupados en
  «Acción interna», «Destino externo» y «Estructura», con búsqueda cuando hay más de 6, «Editar» y «Borrar». Las frases
  enseñadas, los patrones y las reformulaciones siguen en sus listas de siempre.
- **Inicio › Aprender:** «Lo aprendido · ver y editar» abre esa pantalla.

## El editor («Enseñar a Insto»)

Se abre desde «Enseñar», desde «Corregir interpretación» o desde «Editar» en «Lo aprendido». Muestra el pedido
(editable), lo que Insto entendió y tres destinos:

- **Insto** (resolverlo en el teléfono): una acción del selector de acciones (`ActionPickerDialog`, el mismo de las
  frases enseñadas) con sus parámetros. «Reformular el pedido» abre las reformulaciones existentes.
- **ChatGPT** o **el agente** (`DestinationPreferences`).

Alcance: **«Solo esta frase»** o **«Pedidos parecidos»**. La segunda aparece solo cuando hay una estructura segura,
que se muestra antes de guardar («revisá los PR de …», «bajá la música al {número}»). La vista previa dice qué se
guarda, qué reemplaza y qué sigue igual. **Guardar no ejecuta ni envía el pedido**: aprender y ejecutar son
operaciones separadas. Cancelar «Corregir interpretación» deja el caso en «Aprendizaje» (si la opción está encendida
y el texto pasa los filtros).

## Catálogo de acciones enseñables

`TeachableActions` (paquete `phone`) es la única lista de lo que se puede elegir en «Enseñar a Insto», «Corregir
interpretación» y «Frases aprendidas». Cada acción declara id, nombre en castellano, categoría, parámetros
(obligatorios u opcionales, con su validación), lo que necesita en el teléfono y lo que sigue confirmándose al
ejecutarla. Arma el mismo `PhoneCommand` que el pedido hablado, valida los valores antes de armarlo y comprueba que
el comando sobreviva a `PhoneCommandCodec`, así que lo que se guarda es lo que después se ejecuta, sin IA.

- **Selector** (`ActionPicker.kt`): búsqueda sin tildes, categorías plegables, formularios según el tipo de dato
  (número, hora, opciones, app, rutina, escena, acceso directo, dispositivo, enlace), vista previa «Va a hacer: …» y
  avisos de lo que falta (permiso, acceso a notificaciones, una rutina o escena). Elegir o guardar nunca ejecuta.
- **OmniRemote:** la categoría «Otros dispositivos» lista los dispositivos registrados
  (`OmniremoteDeviceDirectory`, que lee el catálogo de `OmniremoteLocalProvider` con su caché, fuera del hilo
  principal) y, para cada uno, solo los controles que anunció. En una Mac no se ofrece «Encender o apagar»: se ofrece
  «Dormir la pantalla», que no apaga la Mac. Reproductores de la Mac: Spotify (app o Chrome), YouTube y YouTube
  Music; Apple Music no. Se guarda el id del dispositivo (`omniremote:N`), nunca el nombre: si se renombra, la frase
  muestra el nombre nuevo; si se borra o deja de anunciar el control, «Lo aprendido» lo avisa y la frase no se
  redirige a otro dispositivo.
- **Qué no se puede enseñar** (`TeachableActions.excluded`, con el motivo de cada una): llamadas, mensajes,
  archivos, cambios y consultas de fecha fija en la agenda, capturas directas, contactos, diagnósticos y todo lo de
  Instinct que no es OmniRemote. `LearnedPhraseStore.allowsManual` delega en `TeachableActions.teachable`, que además
  acepta las variantes que ya se aceptaban de un pedido escrito («despertame los martes a las 7»).
- **Cobertura:** `TeachableActionsTest` recorre cada clase de `PhoneCommand`, cada `PlatformAction`, cada capacidad
  de Instinct y cada intent de `LocalIntentRegistry`; una capacidad nueva que no esté en el catálogo ni en las
  exclusiones hace fallar la prueba. Agregar una acción es agregar una entrada en `TeachableActions`.

## Coordinador

`RoutingLearningCoordinator` (paquete `data`) coordina sobre las dos fuentes de verdad que ya existían:

| Qué | Dónde |
| --- | --- |
| Acción del teléfono | `LearnedPhraseStore` (DataStore `learned_phrases`), con `correction = true` |
| Destino externo exacto | `DestinationPreferences` (preferencias `assistant_routing`), con `correction = true` |
| Estructura externa | `DestinationPreferences.rememberPattern` (como «Siempre mandá este tipo de pedidos al Dot») |
| Estructura interna | `LearnedPhraseStore` con `generalize` (las plantillas de siempre) |

- **Valida:** un solo paso; sin prohibición, condición, hipótesis ni cita; sin destino explícito; no es una orden de
  control; la acción es de las que se pueden enseñar (`allowsManual`: nunca llamadas, mensajes, archivos ni cambios de
  calendario); no es lo que Insto ya hace; `SemanticCommandGuard` acepta la acción para esas palabras.
- **Resuelve contradicciones:** una corrección a Insto borra el destino exacto de las mismas palabras y otras
  correcciones con la misma forma canónica y otra acción; una corrección a ChatGPT o al Dot borra las frases con las
  mismas palabras. Nunca quedan dos reglas activas contradictorias. Una estructura más general no se borra: la frase
  exacta queda como excepción, y la vista previa lo dice.
- **Todo o nada:** antes de escribir toma una instantánea de lo que va a tocar; si una escritura falla, restaura las
  dos fuentes y avisa «No pude guardar la corrección. No cambió nada».
- **Saca el pedido de «Aprendizaje» solo después** de guardar.
- **Revoca** una regla sin tocar nada más.

La copia de seguridad no cambia de formato: `correction` es un campo opcional en las dos fuentes. Una copia vieja se
lee igual (sin correcciones) y una nueva en una versión vieja ignora el campo. Nunca se borra lo ya enseñado.

## Precedencia

En `GeminiCoordinator.interpretUnchecked` y en `MainViewModel.routeTurn`, de arriba abajo:

1. Seguridad, negaciones, condiciones, hipótesis y pedidos mixtos (`RequestSafetyPolicy`, `mixedRequest`).
2. Confirmaciones, continuaciones y respuestas a la tarjeta de destino (antes del coordinador, en el `ViewModel`).
3. Destino explícito («Preguntale a ChatGPT…», «Al Dot: …»): una corrección nunca lo pisa.
4. **Correcciones exactas de la persona** (`lookupCorrection` → `RoutingLearningCoordinator.correctionFor`): la misma
   frase o su forma canónica. Si hay una acción y un destino para las mismas palabras (una copia vieja restaurada), no
   decide ninguna: sigue el enrutamiento normal.
5. Interpretación local (`PhoneCommandParser`, reglas locales activas).
6. Frases y estructuras aprendidas; destinos aprendidos.
7. Reglas semánticas locales (`DestinationCues.recognized`).
8. Gemini Decisions, una sola llamada.
9. Respaldos.

Una corrección no se aplica a borradores, texto compartido, pedidos de varios pasos ni cancelaciones, y nunca evita
permisos ni confirmaciones: el resultado pasa por `SemanticCommandGuard.review` y por el ejecutor como cualquier otro.
Aplicarla no llama a ningún proveedor; funciona sin conexión y con Decisions apagado.

**Capacidades del panel (1.86.0):** las que viven en `MainViewModel.routeTurn` antes del coordinador (cuentas,
catálogo, «¿qué tengo puesto?», resúmenes, feriados, notas, recordatorios, cadenas, búsqueda de ChatGPT, clima y
contexto) se hacen a un lado cuando hay una corrección exacta para esas palabras (`GeminiCoordinator.hasCorrection`,
con las mismas reglas que la aplica: un solo paso, sin destino explícito, sin borrador ni texto compartido). La
consulta es local, sin proveedor ni contadores. Siguen antes que la corrección, como corresponde: la seguridad, las
respuestas a la tarjeta de destino, las continuaciones, el selector de destino, las correcciones por voz de la última
acción («no, a las 8») y lo que está pendiente. Prueba: `CorrectionPrecedenceTest`.

**Una búsqueda por turno, en memoria (2026-12):** `routeTurn` busca la corrección una sola vez
(`GeminiCoordinator.correctionFor`) y la interpretación del mismo texto aplica esa respuesta
(`InterpretationRequest.resolvedCorrection`, atada al texto); otro texto, un borrador o texto compartido buscan la suya.
`LearnedPhraseStore` lee el último valor conocido de su DataStore, compartido por todas sus instancias (pill, Ajustes,
respaldo, coordinador de aprendizaje) y reemplazado al terminar cada escritura, en el orden en que corrieron: una
corrección enseñada, borrada o restaurada desde un respaldo se ve en el pedido siguiente. Solo un arranque en frío lee
DataStore. Antes, cada `store.data.first()` cruzaba al hilo de IO de DataStore en todos los pedidos (la causa de las
fallas de `advisory` de los PR #298 a #300). Pruebas: `CorrectionPrecedenceTest`, `LearnedPhraseStoreTest`.

## Corregir interpretación

Una acción contextual discreta, sin botones permanentes:

- **Pill:** mantener presionada la etiqueta de destino («LOCAL», «CHATGPT», el agente) abre un menú con «Por qué fue
  ahí» y «Corregir interpretación». Con TalkBack son acciones de la fila de estado.
- **Actividad reciente** (Insto Main): mantener presionada una fila, o la acción de TalkBack.
- **Bitácora** (Inicio): «Corregir interpretación» en las opciones de una acción, cuando el teléfono guardó las
  palabras que la pidieron (`ActionTrace`).

Abre el editor con el último pedido interpretado (de los últimos 10 minutos: `RoutedRequests` o la última acción del
panel). No reintroduce pedidos de Slack en «Ahora».

## Por voz

`RouteFollowUp` (sin cambios en lo que ya entendía):

- «Eso era para ChatGPT / para el Dot»: lo manda ahí con confirmación, como antes, y además deja el caso en
  «Aprendizaje» como destino equivocado.
- «La próxima vez mandalo a ChatGPT», «Siempre mandá este tipo de pedidos al Dot»: se guarda por el coordinador
  (exacto o estructura). Solo sobre el pedido en contexto (10 minutos): nunca sobre uno viejo sin relación.
- «Corregí la interpretación anterior», «Eso era para Insto», «La próxima vez resolvelo vos»: abre el editor con el
  último pedido, porque hay que elegir la acción del teléfono.

Nada se reenvía ni se ejecuta en silencio.

## Métricas locales (sin texto)

`LocalCounters`: `LEARNING_SAVED`, `LEARNING_APPLIED`, `LEARNING_CONFLICT`, `LEARNING_AI_AVOIDED` (una corrección
respondió un pedido que habría ido a un proveedor), `LEARNING_REVOKED`, `LEARNING_SAVE_FAILED`.

## Pruebas

- `RoutingLearningCoordinatorTest`: todas las combinaciones (no entendido → Insto/ChatGPT/Dot, Insto ↔ ChatGPT ↔ Dot,
  acción → acción), conflictos, preguntas sí y negaciones/condiciones/hipótesis no, lo que nunca se aprende, fallas de
  escritura en cada fuente con restauración, listado y revocación, estructura con vista previa, persistencia,
  ambigüedad, exportación con el campo nuevo e importación de exportaciones viejas.
- `CorrectionPrecedenceTest`: la corrección le gana a la lectura local, a las reglas locales y a Decisions sin
  llamarlo; seguridad, negaciones, condiciones, mixtos y destino explícito le ganan a la corrección; texto compartido y
  varios pasos no se corrigen; Decisions apagado y sin conexión.
- `MissedRequestsTest`: destino y acción equivocados, «semántico» vs técnico, reenviar no borra la corrección
  pendiente, formato viejo.
- `RouteContinuityTest`: las frases de voz nuevas y «la próxima vez…» solo con contexto.
- `TeachableActionsTest`: cobertura del catálogo, ids únicos, cada acción arma, se valida, pasa por el códec y se
  reconoce al editar; parámetros inválidos; esquemas de OmniRemote; controles por tipo de dispositivo (Android TV,
  Samsung Tizen, Mac); sin Apple Music; dispositivo borrado, renombrado o sin el control; frases viejas.
- `OmniremoteDeviceDirectoryTest`: lista por id, alias, OmniRemote sin respuesta.
- `TeachableLearningTest`: cada acción se enseña y se recupera después de reiniciar; exportar e importar con el id del
  dispositivo; formato viejo; editar y borrar; sin generalización; corrección de ChatGPT o del agente a una acción de
  OmniRemote aplicada sin llamar a ningún proveedor.

## Pendiente de validación en un teléfono

- Menú de la etiqueta de destino en la pill con el dedo y con TalkBack.
- Abrir el editor desde la pill sobre otra app (la pill se cierra y se abre Ajustes › Frases aprendidas).
- Pulsación larga en Actividad reciente y la opción en la Bitácora.
- Las frases de voz nuevas con el transcriptor real (signos de pregunta, «resolvelo vos»).
- El selector de acciones con OmniRemote real: lista de dispositivos, controles de un Android TV, un Samsung Tizen y
  una iMac, y la frase aprendida ejecutada con el dispositivo encendido y apagado.

## Capturas

En [`docs/screenshots/aprendizaje`](screenshots/aprendizaje/README.md): «Aprendizaje», «Lo aprendido», el editor y la
etiqueta de destino de la pill, con letra al 100 % y al 130 %.
