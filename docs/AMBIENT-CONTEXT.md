# Insto Ambient y Context (1.47.0)

Dos capacidades independientes que reutilizan lo que ya existía. Ninguna agrega un router, un ejecutor, un
scheduler, un journal, un servicio permanente, un permiso nuevo ni llamadas a IA en los comandos tradicionales.

| | Ambient | Context |
|---|---|---|
| Pregunta | ¿qué podría necesitar ahora? | ¿a qué se refiere? |
| Interruptor | «Sugerencias según tus hábitos» | Voz e IA › Insto Context › «Entender lo que compartís» |
| IA | nunca | solo para leer lo compartido, con autorización |
| Dónde guarda | `noBackupFilesDir/ambient-state.json` | `noBackupFilesDir/context-memory.json` (solo si se autoriza) |
| En copias / registros | no | no |

## Ambient

Evolución de `HabitSuggestions` / `HabitSuggestionsPanel`. Sigue mostrando como máximo 3 chips en el panel, con la
escena proactiva de 1.46 primero y los ejemplos dinámicos (`LiveExamples`) excluyendo lo que ya muestran.

**Qué se aprende** (`AmbientModel`, puro y determinista). Cuando una acción del panel termina
(`PanelHistory.record`/`settle`), `AmbientStore.recorded` guarda, en segundo plano: la clave de la acción
(`HabitSuggestions.key`, nunca texto libre), la hora y etiquetas gruesas de circunstancia (`Tag`): auriculares,
música sonando, casa o trabajo (solo si Ajustes › Lugares ya los conoce), evento por empezar (solo el tipo: clase,
reunión u otro; nunca el título), cargando, batería baja. Se leen a demanda (`AmbientSignals`), sin listeners ni
polling.

**Puntaje.** Cada observación pesa por recencia (vida media 14 días), afinidad horaria (triángulo de ±90 min), tipo
de día (el otro tipo pesa 0,15) y coincidencia de etiquetas (×1,25 si coincide, ×0,4 si falta, ×0,8 si sobra).
Recurrencia = días distintos; confianza = días/(días+2) · evidencia/(evidencia+1). Califica con 2 días si una
etiqueta coincide (3 si solo cuenta la hora), relevancia ≥ 1 y confianza ≥ 0,3. Cada chip explica por qué aparece
(«Lo hiciste 3 días cerca de esta hora, con auriculares.») al mantenerlo apretado.

**Sin retroalimentación artificial.** Lo ejecutado desde una sugerencia (10 min) es `SUGGESTED`: nunca es evidencia,
y el diario deja de contarlo para los hábitos por horario. Las aceptaciones solo suman a lo que ya califica por sí
mismo. Lo propuesto por Context tampoco se aprende.

**Evidencia negativa.** «Ahora no» oculta 12 h y cuenta como descarte; tres descartes recientes (vida media 21 días)
la ocultan hasta que se desvanecen, así que un cambio de rutina vuelve a aparecer. Mostrada y no usada resta poco.
«No sugerir esto» bloquea para siempre (como antes). «Reiniciar aprendizaje» borra lo aprendido, no los bloqueos.

**Reglas desde el primer uso.** Clase por empezar → «Silenciar hasta las …»; reunión u otro evento → «No molestar
hasta las …»; auriculares sin música y con algo que reanudar → «Seguir escuchando»; mañanas con «¿Cómo viene el
día?». Escena al llegar a casa: la sugerencia proactiva de 1.46, o la escena aprendida en casa.

**Filtros.** Nunca dos chips de la misma familia (dos formas de silenciar o de poner música), nada ya activo (modo,
alarma, música sonando), nada sin permiso (silencio y No molestar requieren el acceso a la política de
notificaciones). Al tocar, se revalida fuera del hilo principal (`HabitSuggestions.stillValid`): si ya no vale, el chip
se va y no se ejecuta nada. Nunca se ejecuta solo: el chip abre la revisión de siempre.

**Caché selectiva.** Vale por la franja de 15 min **y** la firma barata de circunstancias (auriculares, música, carga)
y la generación del aprendizaje: conectar auriculares recalcula, reabrir el panel no. El feedback quita solo su chip.

**Presupuestos.** 80 acciones × 40 observaciones, 12 respuestas de cada tipo, horizonte 60 días (≈20 KB con 1000
observaciones). Las ignoradas se escriben junto con la próxima escritura o a los 10 min. Cálculo: medido en la JVM de
CI con 1000 filas, `suggest` pasa de p50 0,31 ms / p95 0,35 ms a p50 1,16 ms / p95 1,34 ms, siempre fuera del hilo
principal y a lo sumo una vez por franja y circunstancia. Falta medirlo en el teléfono.

## Context

**Recepción.** En Compartir aparecen dos destinos: «Insto» (como siempre: a Instinct por WhatsApp) y **«Entender con
Insto»** (`UnderstandShareAlias`, texto e imágenes). La selección de texto sigue igual. Una imagen se valida antes de
decodificarla (`SharedContentIntents`): URI `content:` con permiso del emisor, JPEG/PNG/WebP, ≤ 12 MB, ≤ 50 Mpx; se
reduce a 1280 px en memoria y no se escribe ningún archivo temporal. La captura de pantalla sigue siendo para
Instinct; leerla con Context queda para otra etapa.

**Extracción.** Primero en el teléfono (`LocalEntityExtractor`): direcciones, teléfonos (con el nombre de la línea),
enlaces http(s), fechas, horas y eventos (fecha y hora juntas). Contenido con datos sensibles (tarjetas con Luhn,
CBU/CVU, DNI/CUIT, contraseñas, códigos) no aporta números ni se guarda ni se manda a la IA. Gemini
(`ContextExtractionClient`, misma clave, transporte, circuito y timeout) solo para una imagen o un texto largo sin
nada reconocible, y solo con «Leer con Gemini» activado o tocado para ese contenido. Una vez por contenido (caché
en memoria por SHA-256, 16 entradas, 1 h) y 30 por día. El contenido viaja citado dentro de un JSON, separado de
las instrucciones; la respuesta debe cumplir un esquema de 4 tipos sin campos extra; cada entidad se valida de
nuevo y, si vino de un texto, tiene que estar en ese texto.

**Memoria.** Tres niveles: inmediato (`ContextSession`, en memoria, 15 min); episódico (7 días, máx. 40, solo
direcciones, eventos, fechas y enlaces, y solo con «Recordar» activado); deliberado («Conservar», máx. 60, hasta
borrarlo). Cada entidad tiene id, tipo, origen, procedencia (observada, inferida, aportada), fecha, confianza y
vencimiento. Nunca el texto ni la imagen. Una dirección que es un lugar guardado se guarda como referencia
(`place:casa`). Ajustes › Insto Context la muestra para corregir o borrar; apagar «Recordar» no borra lo conservado.

**Referencias** (`ReferenceResolver`). Solo se leen pedidos con una marca de referencia («ahí», «ese número», «lo que
dice acá», «que te mostré ayer») o «recordame …» sin hora con un evento a la vista. Se ordenan por recencia,
continuidad (lo recién mostrado primero), nivel y confianza; «ayer» y «hoy» filtran. Dos candidatos cercanos con
distinto valor → «¿Cuál dirección? 1) … 2) …», nunca una suposición. Sin candidato → se dice. El resultado va a la
revisión de siempre (plan con «Confirmar»); guardar un contacto abre Contactos y abrir un enlace abre el navegador,
donde la persona completa. A la IA nunca se manda la memoria.

**Recorrido rápido.** El gancho está en `routeFloatingRequest` después de la gramática local: sin nada a la vista ni
en memoria no hace nada; con algo, normaliza y prueba una regex (p50 2 µs, p95 4 µs en la JVM). Sin disco, red ni IA.
Context apagado: el gancho no hace nada y el texto compartido sigue como `sourceContext`.

## Centro de salud

Contadores (`LocalCounters`, solo números): aprendidas, hechas desde sugerencia, aceptadas, «Ahora no»,
bloqueadas, vencidas al tocar, caché/cálculo; recibidos, rechazados, extracciones locales/IA/reutilizadas/fallidas,
referencias resueltas/ambiguas/sin dato, acciones, conservados/olvidados. Más una línea agregada por día:
aceptación y descarte de sugerencias, referencias resueltas y lecturas con IA reutilizadas.

## Validar en el teléfono

- Ambient: chips con auriculares (cableados, Bluetooth, BLE), en casa por wifi, antes de una clase; «Ahora no» y la
  explicación; latencia del cálculo en un equipo de gama media.
- Context: «Entender con Insto» en el menú Compartir de WhatsApp, Galería y Chrome; imágenes HEIC (se rechazan) y
  grandes; «Leer con Gemini»; «guardá ese contacto» abre Contactos; Android 15/16 (lanzar Contactos o el navegador
  desde el panel).
