# Reconocimiento de intents en español

La línea base se midió sobre `1689b30` con el test de medición, antes de editar el código de producción. Las dos mediciones usaron Java 21 y el script JVM del repositorio.

| Métrica offline | Antes | Después |
| --- | ---: | ---: |
| Rutas resueltas en local sin Gemini | 96/155 (61,94 %) | 120/155 (77,42 %) |
| Llamadas a Decisions por pedido | 35/155 (0,2258) | 11/155 (0,0710) |
| Solicitud a Decisions en bytes UTF-8, promedio (mín.–máx.) | 34 713,61 (34 691–34 749) | 10 741,61 (10 719–10 777) |
| Resolución local, mediana / p95 | 120 761 / 316 255 ns | 86 660 / 224 707 ns |
| Falsos positivos en restricciones | 0 | 0 |
| Acciones locales indebidas en casos ambiguos | 1 | 0 |
| Derivaciones incorrectas a Instinct | 0 | 0 |
| Consultas esperadas sin Query / con ejecución indebida | 0 / 0 | 0 / 0 |

`IntentCoverageTest.offlineMetrics` registra el resultado, los IDs devueltos por el clasificador falso, las extracciones simuladas y los bytes de `buildRequest(texto)` para cada pedido, incluso cuando Decisions no interviene. El corpus aporta 110 pedidos iniciales y 21 continuaciones de borrador. Los 24 casos nuevos se suman como entradas independientes, incluidas las variantes coincidentes con el corpus. Las continuaciones usan `DraftPlan.reply`, como en las pruebas existentes.

El recuento de rutas locales incluye acciones, planes, aclaraciones y consultas que no necesitaron clasificador ni extractor. Excluye rechazos y borradores que todavía necesitan datos. Mide tráfico, por lo que incluye el `OpenApp("musica")` indebido de la línea base. La fila de ambiguos recoge ese error por separado.

El tiempo mide solo `PhoneCommandParser.parse` (incluido el registro), con 10 pasadas de calentamiento y 30 pasadas medidas sobre los 134 pedidos iniciales. Se usa el percentil de rango más próximo. Los tiempos dependen de la JVM y del entorno. No se midió latencia de red ni precisión de Gemini.

«Dame un poco de luz» y «Poné algo de los Beatles» se ejercitaron con las respuestas simuladas `torch_on` y `music`, respectivamente. «Necesito una cuenta regresiva de diez minutos» ya fue local en la línea base. Las otras alternativas pasan por el parser según los resultados registrados por el test.

Comandos de reproducción de la medición

```sh
./gradlew :app:testDebugUnitTest --tests com.example.phone.IntentCoverageTest --info
# Alternativa JVM del repositorio
# (hasta 1.11.1) python scripts/test-phone-core.py com.example.phone.IntentCoverageTest
```

## Frases aprendidas con parámetros y formas parecidas (1.12.0)

Medido el 2026-11-20 con `IntentCoverageTest.learnedPhrasesKeepRestrictionsAndAmbiguitiesOutOfLocalActions`. Usa un `LearnedPhraseStore` real sobre `PhraseTestDataStore`, con 12 frases sembradas (7 manuales y 5 aprendidas solas) y 38 pedidos en cinco grupos: expresiones rioplatenses (7), frases con un valor nuevo (8), variantes de forma o de transcripción (7), ambigüedades (8) y negaciones y restricciones (8). El clasificador y el extractor son simulados y devuelven la acción plausible, incluso para negaciones, para medir qué detiene el teléfono por sí mismo. «Antes» es el mismo arnés sobre `ee724f3`, en un worktree; ahí el almacén no tiene `resolveApp`, porque no existía.

| Métrica (38 pedidos con frases aprendidas) | Antes (`ee724f3`) | Después |
| --- | ---: | ---: |
| Resoluciones locales sin Gemini | 1/38 (2,63 %) | 21/38 (55,26 %) |
| Llamadas a Decisions por pedido | 34/38 (0,8947) | 10/38 (0,2632) |
| Falsos positivos en restricciones | 3 | 0 |
| Acciones locales indebidas | 0 | 0 |
| Derivaciones incorrectas a Instinct | 0 | 0 |

El corpus de 155 pedidos con una instalación limpia no cambia: 120/155 (77,42 %) local, 11 llamadas a Decisions (0,0710), 0 falsos positivos y 0 derivaciones incorrectas a Instinct.

Notas:

- Los tres falsos positivos de «antes» no eran frases aprendidas. «Ni se te ocurra prender la luz del pasillo», «Luz del pasillo salvo que esté durmiendo» y «Dale, no, luz del pasillo no» pasaban la política de seguridad y el clasificador simulado los ejecutaba. `RequestSafetyPolicy.rejection` ahora reconoce «ni», «jamás» y «tampoco» al comienzo, también después de «che», «dale», «bueno» o «a ver»; las condiciones «salvo que», «excepto que», «a no ser que» y «sin que»; y un «no» final.
- «El fideo en media hora» iba a Decisions porque `CommandDuration` no interpretaba «media hora». Desde «Duraciones habladas en local» (abajo) se resuelve en el teléfono.
- «Prendeme modo fiesta» coincide con dos frases manuales de acción distinta. El índice no elige y el pedido sigue el flujo normal.
- Los ambiguos y negativos que llegan a Decisions terminan en aclaración, rechazo o una acción propuesta por el proveedor, nunca en una acción local.

Reproducir:

```sh
./gradlew :app:testDebugUnitTest --tests com.example.phone.IntentCoverageTest
# Las líneas LEARNED_METRICS y METRICS quedan en app/build/test-results/testDebugUnitTest/TEST-com.example.phone.IntentCoverageTest.xml
```

`IntentCoverageTest` usa el almacén de frases (DataStore), así que ahora corre con Gradle. `scripts/test-phone-core.py` saltea las pruebas que importan `com.example.data`.

## Duraciones habladas en local (1.38.0)

Medido el 2026-12-06 con `IntentCoverageTest` (las líneas `METRICS` y `LEARNED_METRICS` de la corrida local), después del cambio. `CommandDuration` entiende «media hora», «hora y media», «un cuarto de hora», «tres cuartos de hora», «hora y cuarto», «minuto y medio» y «medio minuto». El corpus de pedidos sueltos suma 5 casos: «Poné un temporizador de media hora», «Temporizador de una hora y media», «No molestar por una hora y media», «Despertame a las ocho y media de la mañana» (hora del reloj, no duración) y «Poné una alarma a las ocho y media» (ambiguo: pide el período, nunca un temporizador). No se midió el «antes» de este corpus ampliado.

| Métrica | Después |
| --- | ---: |
| Corpus general: rutas locales sin Gemini | 125/160 (78,13 %) |
| Corpus general: llamadas a Decisions por pedido | 11/160 (0,0688) |
| Corpus general: falsos positivos / derivaciones incorrectas a Instinct | 0 / 0 |
| Frases aprendidas: resoluciones locales sin Gemini | 22/38 (57,89 %) |
| Frases aprendidas: llamadas a Decisions por pedido | 9/38 (0,2368) |
| Frases aprendidas: acciones locales indebidas / falsos positivos en restricciones | 0 / 0 |

Frente a la tabla de 1.12.0 (21/38 y 10 llamadas), la diferencia es «El fideo en media hora», que ahora llena la duración de la plantilla aprendida sin Decisions.

## «Necesitó IA» y reglas en prueba (Unreleased)

Medido el 2026-12-06 con `IntentCoverageTest.offlineMetrics` (línea `METRICS`, campos nuevos al final; las listas `NEEDS_AI` y `SHADOW` salen en el mismo XML). Hasta ahora el «local» sumaba solo lo que ejecuta, consulta o aclara: las negaciones y restricciones que el teléfono rechaza bien quedaban del lado de «no local», como si necesitaran IA. La medición nueva separa cuatro números: **resuelto en el teléfono** (ejecuta, consulta o aclara), **rechazado correctamente en el teléfono** (grupos donde nada debe ejecutarse), **borrador incompleto resuelto en el teléfono** y **necesitó IA** (Decisions o la extracción; en el arnés no hay Groq). Un rechazo local de algo que sí debía ejecutarse se cuenta aparte (`rejected_on_phone_wrongly`).

«Antes» es `762d59a` con la prueba nueva y el código de producción sin tocar. «Después» suma al corpus dos ambiguos («Dame luz», «Necesito luz», grupo `ambiguous_ai`: el teléfono nunca actúa solo, decide la IA o una aclaración), de ahí los 162 pedidos.

| Métrica | Antes (160) | Después (162) |
| --- | ---: | ---: |
| Resuelto en el teléfono | 125 (78,13 %) | 125 (77,16 %) |
| Rechazado correctamente en el teléfono | 22 (13,75 %) | 22 (13,58 %) |
| Borrador incompleto resuelto en el teléfono | 1 (0,63 %) | 1 (0,62 %) |
| Rechazado en el teléfono por error | 1 | 1 |
| **Necesitó IA** | **11 (6,88 %)** | **13 (8,02 %)** |
| Necesitaría IA si las reglas en prueba estuvieran activas | — | 10 (6,17 %) |
| Falsos positivos / derivaciones incorrectas a Instinct | 0 / 0 | 0 / 0 |
| `PhoneCommandParser.parse`, mediana / p95 | 92 480 / 229 502 ns | 99 536 / 255 498 ns |

Las cuatro reglas nuevas entran **en prueba** (`SHADOW`): no cambian ninguna ruta, así que en el teléfono «necesitó IA» no baja todavía. En el corpus proponen algo para 3 de los pedidos que necesitaron IA, y en los 3 coinciden con lo que ejecutó la IA simulada; ninguna propone nada en restricciones, ambiguos ni consultas (`SHADOW_METRICS … agree_with_ai=3 differ_from_ai=0 false_positives=0`). El parser no cambió: la diferencia del p95 (+11 %, dentro del 20 % admitido) es ruido de la JVM. Proponer cuesta 89 µs en el p95 (`LocalRulesTest`, `LOCAL_RULES_PROPOSE`) y se calcula fuera del hilo principal, en paralelo con la IA.

Las demás cifras no cambian: `LEARNED_METRICS` 22/38 local, 0 acciones locales indebidas, 0 falsos positivos en restricciones; `SemanticGuardCorpusTest` 0/196 acciones incorrectas aceptadas.

«Rechazado en el teléfono por error» es «terminá este modo temporal y volvé al estado anterior»: la «y» lo parte en dos pasos y el segundo no se entiende. Ya pasaba antes y no se tocó en este cambio.

### Lo que sigue necesitando IA y por qué

| Pedido | Decisión | Motivo |
| --- | --- | --- |
| seguí contando el tiempo | Regla en prueba `stopwatch.keep_counting` | Familia cerrada: «seguir/continuar» + «contando el tiempo» |
| pará lo que estoy escuchando | Regla en prueba `media.pause_what_plays` | Familia cerrada: «pausar/parar/detener/frenar» + «lo que estoy escuchando / lo que suena» |
| quiero preparar una foto con la cámara | Regla en prueba `camera.prepare_photo` | «Preparar» + foto **con la cámara**; «sacá una foto» ya es otra acción del catálogo (capturar), por eso solo «preparar» |
| necesito luz acá | Ambiguo a propósito | «Luz» sin «linterna» puede ser una luz de Omniremote, como «apagá la luz» |
| Dame un poco de luz | Ambiguo a propósito | Ídem |
| dejá de iluminar | Ambiguo a propósito | Ídem: no nombra la linterna |
| avisame en diez minutos | Ambiguo a propósito | «Avisame» también es un recordatorio (`UserReminderParser`): la misma forma en dos familias |
| encontrá farmacias por acá | Necesita contexto o mundo | Lugares |
| encontrá canciones de Soda Stereo | Necesita contexto o mundo | Nombre propio, búsqueda libre |
| Poné algo de los Beatles | Necesita contexto o mundo | Nombre propio; «poné algo de comer» no es música |
| necesito entrar a Spotify | Necesita contexto o mundo | «Entrar a» admite cualquier destino (una cuenta, una reunión, una web) |
| Dame luz, Necesito luz (nuevos) | Ambiguo a propósito | Ver arriba |

Reproducir:

```sh
scripts/test.sh IntentCoverageTest LocalRulesTest
# METRICS, NEEDS_AI, SHADOW y SHADOW_METRICS en app/build/test-results/testDebugUnitTest/TEST-com.example.phone.IntentCoverageTest.xml
```
