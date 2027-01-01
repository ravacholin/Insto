package com.example.phone

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local operational counters for the Centro de salud: how often Insto does costly or frequent work. Counts only,
 * never content. Increments are in memory (a hot path such as the accessibility service pays one atomic add);
 * [LocalCountersStore] moves them to disk, per day, now and then. Pure, so it is tested without Android.
 */
object LocalCounters {
  enum class Key(val id: String, val label: String) {
    ACCESSIBILITY_EVENTS("accessibility.events", "Eventos de accesibilidad recibidos"),
    POLL_PANEL("poll.panel", "Sondeos del buzón al abrir el panel"),
    POLL_APP_OPENED("poll.app_opened", "Sondeos del buzón al abrir Insto"),
    POLL_NOTIFICATION("poll.notification", "Sondeos del buzón por una notificación de Slack"),
    POLL_DOORBELL("poll.doorbell", "Sondeos del buzón por el timbre"),
    POLL_BACKUP("poll.backup", "Sondeos del buzón de respaldo"),
    POLL_SKIPPED_DOORBELL("poll.skipped_doorbell", "Sondeos del panel evitados por el timbre sano"),
    MAILBOX_HTTP("mailbox.http", "Intercambios HTTP del buzón"),
    TRANSCRIPTION_DOUBTFUL("transcription.doubtful", "Transcripciones rechazadas por baja confianza"),
    SPECULATION_USED("speculation.used", "Transcripciones anticipadas usadas"),
    SPECULATION_DISCARDED("speculation.discarded", "Transcripciones anticipadas descartadas"),
    SPECULATION_FAILED("speculation.failed", "Transcripciones anticipadas fallidas"),
    // Transcription fallback (docs/TRANSCRIPCION-RESPALDO.md): which provider, why, and what came after. Counts only.
    TRANSCRIPTION_LOCAL("transcription.local", "Transcripciones con reconocimiento local"),
    FALLBACK_OFFLINE("fallback.offline", "Respaldo local: sin Internet"),
    FALLBACK_CIRCUIT("fallback.circuit", "Respaldo local: circuito de Groq abierto"),
    FALLBACK_TIMEOUT("fallback.timeout", "Respaldo local: Groq tardó demasiado"),
    FALLBACK_NETWORK("fallback.network", "Respaldo local: error de red con Groq"),
    FALLBACK_QUOTA("fallback.quota", "Respaldo local: cuota de Groq"),
    FALLBACK_AUTH("fallback.auth", "Respaldo local: clave de Groq"),
    FALLBACK_SERVER("fallback.server", "Respaldo local: error del servidor de Groq"),
    FALLBACK_UNAVAILABLE("fallback.unavailable", "Respaldo local: servicio de Groq no disponible"),
    FALLBACK_RESPONSE("fallback.response", "Respaldo local: respuesta inválida o vacía de Groq"),
    LOCAL_FAILED("local.failed", "Reconocimientos locales sin texto"),
    LOCAL_TOO_LONG("local.too_long", "Audios demasiado largos para el reconocimiento local"),
    LOCAL_RESOLVED("local.resolved", "Pedidos con texto local interpretados en el teléfono"),
    LOCAL_NEEDS_INTERNET("local.needs_internet", "Pedidos con texto local que necesitaban Internet"),
    LOCAL_CONFIRMATION("local.confirmation", "Pedidos con texto local que pidieron confirmación"),
    LOCAL_EXECUTED("local.executed", "Acciones ejecutadas con texto local"),
    TRANSCRIPTION_CIRCUIT_OPENED("transcription.circuit_opened", "Aperturas del circuito de transcripción"),
    // Groq Whisper quality (speech/TranscriptionDiagnostics.kt): which model, empty answers, API errors. Counts only.
    // Answers received, early (anticipadas) and rejected ones included: not the texts used (see «Calidad y latencia»).
    TRANSCRIPTION_GROQ_V3("transcription.groq_v3", "Respuestas de Groq Large V3 (con anticipadas y rechazadas)"),
    TRANSCRIPTION_GROQ_TURBO("transcription.groq_turbo", "Respuestas de Groq Large V3 Turbo (con anticipadas y rechazadas)"),
    TRANSCRIPTION_GROQ_EMPTY("transcription.groq_empty", "Transcripciones vacías de Groq"),
    TRANSCRIPTION_GROQ_SOME_DOUBT("transcription.groq_some_doubt", "Transcripciones aceptadas con algún tramo dudoso"),
    TRANSCRIPTION_GROQ_ERROR("transcription.groq_error", "Errores de Groq al transcribir"),
    // Gemini Transcribe 1 (docs/TRANSCRIPCION-GEMINI.md): answers, empty answers, errors and Groq taking over. Counts only.
    TRANSCRIPTION_GEMINI("transcription.gemini", "Respuestas de Gemini Transcribe 1 (con anticipadas)"),
    TRANSCRIPTION_GEMINI_EMPTY("transcription.gemini_empty", "Transcripciones vacías de Gemini Transcribe 1"),
    TRANSCRIPTION_GEMINI_ERROR("transcription.gemini_error", "Errores de Gemini Transcribe 1 al transcribir"),
    TRANSCRIPTION_GROQ_AFTER_GEMINI("transcription.groq_after_gemini", "Transcripciones de Groq tras una falla de Gemini"),
    // Gemini Transcribe Live 1 (docs/TRANSCRIPCION-GEMINI-LIVE.md): finals, empty finals, disconnections, quotas and
    // the sessions whose recording went to the chain instead. Counts only.
    TRANSCRIPTION_LIVE("transcription.live", "Transcripciones definitivas de Gemini Transcribe Live 1"),
    TRANSCRIPTION_LIVE_EMPTY("transcription.live_empty", "Transcripciones vacías de Gemini Transcribe Live 1"),
    TRANSCRIPTION_LIVE_DISCONNECT("transcription.live_disconnect", "Desconexiones de Gemini Transcribe Live 1"),
    TRANSCRIPTION_LIVE_QUOTA("transcription.live_quota", "Cuotas agotadas de Gemini Transcribe Live 1"),
    TRANSCRIPTION_LIVE_FALLBACK("transcription.live_fallback", "Grabaciones que pasaron de Live a la cadena de respaldo"),
    TRANSCRIPTION_LOCAL_SELECTED("transcription.local_selected", "Transcripciones locales por elección (sin subir audio)"),
    // 1.72.0 (docs/TRANSCRIPCION-GEMINI-LIVE.md, «Fin del habla y preinterpretación»). Counts only, never the texts.
    LIVE_PREINTERPRETATION_USED("live.preinterpretation_used", "Live: preinterpretaciones locales usadas"),
    LIVE_PREINTERPRETATION_DISCARDED("live.preinterpretation_discarded", "Live: preinterpretaciones descartadas (cambió el texto)"),
    LIVE_ENDPOINT_EARLY("live.endpoint_early", "Live: cortes adelantados por una orden completa"),
    LIVE_ENDPOINT_LONGER("live.endpoint_longer", "Live: esperas alargadas por una frase sin terminar"),
    // Semantic routing (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): how the destination was decided and how delivery
    // ended. Counts only, never the texts. A query correctly sent to ChatGPT is never a failed local command.
    ROUTE_EXPLICIT("route.explicit", "Destinos externos pedidos explícitamente"),
    ROUTE_LEARNED("route.learned", "Destinos externos por preferencia aprendida"),
    ROUTE_LOCAL_RULE("route.local_rule", "Destinos externos reconocidos en el teléfono, sin Decisions"),
    ROUTE_CHATGPT("route.chatgpt", "Consultas clasificadas para ChatGPT por Decisions"),
    ROUTE_DOT("route.dot", "Tareas clasificadas para el agente por Decisions"),
    ROUTE_AMBIGUOUS("route.ambiguous", "Pedidos ambiguos: destino por decidir (no es una falla)"),
    ROUTE_FALLBACK("route.fallback", "Destinos sugeridos por el respaldo (siempre con confirmación)"),
    ROUTE_FAILURE("route.failure", "Fallos técnicos que dejaron el destino a elección"),
    ROUTE_AUTO("route.auto", "Entregas externas sin confirmación"),
    // 1.85.0: the quick destination selector. Counts only.
    ROUTE_MANUAL("route.manual", "Pedidos con destino elegido en el selector (ChatGPT o el agente)"),
    ROUTE_MANUAL_INSTO_REFUSED("route.manual_insto_refused", "Pedidos elegidos para Insto que no eran una acción del teléfono"),
    ROUTE_CONFIRMED("route.confirmed", "Destinos sugeridos confirmados en la tarjeta"),
    ROUTE_CORRECTED("route.corrected", "Destinos corregidos a mano"),
    ROUTE_LEARNED_SAVED("route.learned_saved", "Preferencias de destino guardadas con autorización"),
    // 1.84.0: continuity and corrections after an automatic route. Counts only, never the texts.
    ROUTE_CONTINUED("route.continued", "Continuaciones de un pedido anterior (hilo del agente o consulta nueva)"),
    ROUTE_POST_CORRECTION("route.post_correction", "Destinos corregidos después del envío automático"),
    ROUTE_DUPLICATE_AVOIDED("route.duplicate_avoided", "Reenvíos que pidieron confirmación porque el pedido ya podía haber llegado"),
    ROUTE_FOLLOW_UP_ANSWERED("route.follow_up_answered", "Consultas sobre el último pedido respondidas en el teléfono"),
    ROUTE_PATTERN_SAVED("route.pattern_saved", "Patrones de destino guardados con autorización"),
    ROUTE_ALTERNATIVE_DIRECT("route.alternative_direct", "Pedidos interpretados por Groq sin Gemini disponible"),
    // Hybrid interpretation (docs/INTERPRETACION-HIBRIDA.md): readings of the wording that Decisions reviewed. Counts only.
    HYBRID_REFUSAL_REVIEWED("hybrid.refusal_reviewed", "Rechazos por la forma del pedido revisados por Decisions"),
    HYBRID_REFUSAL_CLEARED("hybrid.refusal_cleared", "Rechazos por la forma del pedido que Decisions despejó (con confirmación)"),
    HYBRID_REFUSAL_CONFIRMED("hybrid.refusal_confirmed", "Rechazos por la forma del pedido que Decisions confirmó"),
    HYBRID_DISCREPANCY("hybrid.discrepancy", "Discrepancias entre la lectura del teléfono y la de Decisions"),
    HYBRID_RECONSIDERED("hybrid.reconsidered", "Reconsideraciones semánticas de una clasificación dudosa"),
    HYBRID_RECONSIDERATION_IMPROVED("hybrid.reconsideration_improved", "Reconsideraciones que llegaron a una acción con certeza"),
    HYBRID_ENTITY_RESOLVED("hybrid.entity_resolved", "Entidades elegidas por Decisions entre candidatos reales"),
    // 1.85.0 (docs/APRENDIZAJE.md): learning and correcting interpretations. Counts only, never the texts.
    LEARNING_SAVED("learning.saved", "Correcciones de interpretación guardadas desde Aprendizaje"),
    LEARNING_APPLIED("learning.applied", "Pedidos resueltos por una corrección guardada"),
    LEARNING_CONFLICT("learning.conflict", "Reglas contradictorias detectadas y resueltas al guardar una corrección"),
    LEARNING_AI_AVOIDED("learning.ai_avoided", "Pedidos que una corrección resolvió sin consultar Gemini Decisions"),
    LEARNING_REVOKED("learning.revoked", "Reglas aprendidas borradas desde Aprendizaje"),
    LEARNING_SAVE_FAILED("learning.save_failed", "Correcciones que no se pudieron guardar (sin cambios a medias)"),
    CHATGPT_HANDED_OFF("chatgpt.opened", "Consultas de texto derivadas a ChatGPT"),
    CHATGPT_FAILED("chatgpt.failed", "Errores al derivar consultas a ChatGPT"),
    // The automatic send inside ChatGPT (docs/ENRUTAMIENTO-SEMANTICO.md «Envío automático en ChatGPT»): how it ended
    // and how long it took from the launch. Technical counts only, never the query nor the screen; no delivery state.
    CHATGPT_SEND_CLICKED("chatgpt.send.click", "ChatGPT: Enviar con el clic de accesibilidad"),
    CHATGPT_SEND_GESTURE("chatgpt.send.gesture", "ChatGPT: Enviar con el toque alternativo (el clic falló)"),
    CHATGPT_SEND_CLICK_FAILED("chatgpt.send.click_failed", "ChatGPT: el clic en Enviar falló y no se pudo tocar"),
    CHATGPT_SEND_GESTURE_CANCELLED("chatgpt.send.gesture_cancelled", "ChatGPT: Android canceló el toque alternativo"),
    CHATGPT_SEND_OBSERVED("chatgpt.send.observed", "ChatGPT: consulta vista en la conversación después del envío"),
    CHATGPT_SEND_BOX_EMPTIED("chatgpt.send.box_emptied", "ChatGPT: caja vacía después del envío, sin ver la consulta en la conversación"),
    CHATGPT_SEND_STILL_IN_BOX("chatgpt.send.still_in_box", "ChatGPT: la consulta siguió en la caja después del envío"),
    CHATGPT_SEND_UNOBSERVED("chatgpt.send.unobserved", "ChatGPT: envío sin verificar (ChatGPT dejó la pantalla u otro pedido)"),
    CHATGPT_SEND_LATENCY_MS("chatgpt.send.latency_ms", "ChatGPT: milisegundos sumados desde la apertura hasta Enviar"),
    CHATGPT_ASSIST_SERVICE_OFF("chatgpt.assist.service_off", "ChatGPT: accesibilidad desconectada al abrir"),
    CHATGPT_ASSIST_ALREADY_SENT("chatgpt.assist.already_sent", "ChatGPT: la consulta salió sin el toque de Insto"),
    CHATGPT_ASSIST_PREPARED("chatgpt.assist.prepared", "ChatGPT: consulta lista, envío automático apagado"),
    CHATGPT_ASSIST_OTHER_TEXT("chatgpt.assist.other_text", "ChatGPT: la caja tenía otro texto"),
    CHATGPT_ASSIST_WRITE_FAILED("chatgpt.assist.write_failed", "ChatGPT: no se pudo escribir la consulta"),
    CHATGPT_ASSIST_TAKEN_OVER("chatgpt.assist.taken_over", "ChatGPT: la persona tomó el control"),
    CHATGPT_ASSIST_NO_WINDOW("chatgpt.assist.no_window", "ChatGPT: venció el plazo sin ChatGPT en pantalla"),
    CHATGPT_ASSIST_NO_COMPOSER("chatgpt.assist.no_composer", "ChatGPT: venció el plazo sin encontrar la caja"),
    CHATGPT_ASSIST_NO_SEND("chatgpt.assist.no_send", "ChatGPT: venció el plazo sin Enviar habilitado"),
    // An extraction started alongside Groq's confirmation and thrown away because Groq did not confirm.
    EXTRACTION_DISCARDED_UNVERIFIED("extraction.discarded_unverified", "Extracciones descartadas porque Groq no confirmó"),
    // Which source answered each weather query (docs/WEATHER-SMN.md, «Indicador de fuente»). Counts only.
    WEATHER_SMN("weather.smn", "Clima: respondió el SMN"),
    WEATHER_SMN_MODEL("weather.smn_model", "Clima: respondió el modelo del SMN"),
    WEATHER_OPEN_METEO("weather.open_meteo", "Clima: respondió Open-Meteo"),
    WEATHER_SAVED("weather.saved", "Clima: se mostró un dato guardado"),
    WEATHER_NONE("weather.none", "Clima: ninguna fuente respondió"),
    // «Desbloquear y seguir» (docs/releases/Unreleased.md): a panel request stopped only by the lock screen.
    UNLOCK_RESUMED("unlock.resumed", "Pedidos reanudados tras desbloquear"),
    UNLOCK_CANCELLED("unlock.cancelled", "Desbloqueos cancelados"),
    // How many panel requests still need the model (docs/metrics/intents-baseline.md, «Necesitó IA»). Counts only.
    REQUESTS_INTERPRETED("requests.interpreted", "Pedidos interpretados"),
    REQUESTS_NEEDED_AI("requests.needed_ai", "Pedidos que necesitaron IA (Decisions, extracción o Groq)"),
    // 1.39.0 (docs/releases/Unreleased.md). Counts only.
    CHAIN_LOCAL("chain.local", "Pedidos encadenados resueltos en el teléfono"),
    ANSWERS_SPOKEN("answers.spoken", "Respuestas leídas"),
    VOICE_UNAVAILABLE("answers.voice_unavailable", "Voz no disponible"),
    HABIT_SHOWN("habits.shown", "Sugerencias mostradas"),
    HABIT_USED("habits.used", "Sugerencias usadas"),
    // 1.40.0 (docs/releases/Unreleased.md). Counts only, never the texts.
    NOTES_CHANGED("notes.changed", "Cambios en notas y listas"),
    NOTES_READ("notes.read", "Listas y notas consultadas"),
    FOLLOW_UP_LISTENED("follow_up.listened", "Seguimientos escuchados"),
    FOLLOW_UP_USED("follow_up.used", "Seguimientos usados"),
    AI_PHRASE_LEARNED("ai.phrase_learned", "Frases aprendidas desde la IA"),
    CONTACT_REMEMBERED("contacts.remembered", "Contactos por apodo o elección recordada"),
    CONTACT_DISCARDED("contacts.discarded", "Apodos o elecciones descartados por un cambio en la agenda"),
    SETTINGS_BY_VOICE("settings.voice", "Ajustes abiertos por voz"),
    // 1.44.0 (docs/releases/Unreleased.md). Counts only, never the texts.
    CATALOG_OPENED("catalog.opened", "Catálogo abierto"),
    CATALOG_EXAMPLE_TRIED("catalog.example", "Ejemplos probados desde el catálogo"),
    PHRASE_TAP_CORRECTED("phrase.tap_corrected", "Frases corregidas tocando"),
    VOCABULARY_ADDED("vocabulary.added", "Palabras agregadas al vocabulario"),
    NOW_STRIP_USED("now_strip.used", "Franja Ahora usada"),
    NOW_STRIP_ACTION("now_strip.action", "Acciones desde la franja"),
    FIX_OFFERED("fix.offered", "Errores con arreglo ofrecido"),
    FIX_TAPPED("fix.tapped", "Arreglos tocados"),
    FIX_RESUMED("fix.resumed", "Pedidos retomados después de un arreglo"),
    // 1.46.0 (docs/releases/Unreleased.md): sugerencias proactivas, per function. Counts only, never names or texts.
    PROACTIVE_SCENE_SHOWN("proactive.scene_shown", "Escena sugerida: avisos mostrados"),
    PROACTIVE_SCENE_ACCEPTED("proactive.scene_accepted", "Escena sugerida: aceptados"),
    PROACTIVE_SCENE_DISMISSED("proactive.scene_dismissed", "Escena sugerida: descartados"),
    PROACTIVE_RAIN_SHOWN("proactive.rain_shown", "Aviso de lluvia: avisos mostrados"),
    PROACTIVE_RAIN_ACCEPTED("proactive.rain_accepted", "Aviso de lluvia: pronóstico abierto"),
    PROACTIVE_RAIN_DISMISSED("proactive.rain_dismissed", "Aviso de lluvia: descartados"),
    PROACTIVE_RAIN_NO_DATA("proactive.rain_no_data", "Aviso de lluvia: sin datos"),
    // 1.58.0: the one retry after a forecast without data, when the network returns or 15 minutes later.
    PROACTIVE_RAIN_RETRY("proactive.rain_retry", "Aviso de lluvia: reintentos sin datos"),
    // 1.107.0: «Lluvia inminente (prueba)». Counts only, never places.
    NOWCAST_QUERY("nowcast.query", "Lluvia inminente: consultas a Rainbow"),
    NOWCAST_REPEATED("nowcast.repeated", "Lluvia inminente: consultas con los datos de la anterior"),
    NOWCAST_FAILED("nowcast.failed", "Lluvia inminente: consultas sin dato"),
    NOWCAST_SHOWN("nowcast.shown", "Lluvia inminente: avisos mostrados"),
    NOWCAST_SILENCED("nowcast.silenced", "Lluvia inminente: avisos silenciados por una escena"),
    NOWCAST_RETRACTED("nowcast.retracted", "Lluvia inminente: avisos retirados"),
    NOWCAST_OPENED("nowcast.opened", "Lluvia inminente: avisos abiertos"),
    // 1.116.0: the two notices for the storms.
    NOWCAST_HEAVIER("nowcast.heavier", "Lluvia inminente: avisos «Se larga fuerte»"),
    NOWCAST_LATE("nowcast.late", "Lluvia inminente: avisos «Está empezando a llover»"),
    NOWCAST_STOP("nowcast.stop", "Lluvia inminente: avisos de que está por parar"),
    NOWCAST_OMISSION("nowcast.omission", "Lluvia inminente: omisiones anotadas"),
    // 1.109.0: the radar as a second source.
    NOWCAST_DETECTED("nowcast.detected", "Lluvia inminente: omisiones detectadas"),
    NOWCAST_RADAR("nowcast.radar", "Lluvia inminente: cuadros de radar descargados"),
    NOWCAST_RADAR_ONLY("nowcast.radar_only", "Lluvia inminente: lluvias previstas solo por el radar"),
    // 1.58.0: the audio focus of a capture given back by the safety net (an exit that did not give it back).
    AUDIO_FOCUS_SAFETY_NET("audio_focus.safety_net", "Foco de audio: liberado por la red de seguridad"),
    // 1.58.0: the evening notice before a holiday with an alarm set.
    HOLIDAY_NOTICE_SHOWN("holiday.notice_shown", "Feriados: avisos de la víspera mostrados"),
    HOLIDAY_NOTICE_DISMISSED("holiday.notice_dismissed", "Feriados: avisos descartados"),
    // 1.61.0: the evening before a working day without an alarm.
    WORKDAY_ALARM_SHOWN("holiday.workday_alarm_shown", "Día laborable sin alarma: avisos mostrados"),
    WORKDAY_ALARM_DISMISSED("holiday.workday_alarm_dismissed", "Día laborable sin alarma: avisos descartados"),
    // 1.62.0: a notice on screen checked again when the next alarm changed.
    WORKDAY_ALARM_RETRACTED("holiday.workday_alarm_retracted", "Día laborable sin alarma: avisos retirados al poner la alarma"),
    HOLIDAY_NOTICE_RETRACTED("holiday.notice_retracted", "Feriados: avisos retirados al sacar la alarma"),
    HOLIDAY_NOTICE_CORRECTED("holiday.notice_corrected", "Feriados: avisos corregidos a la nueva hora"),
    ARRIVAL_DRAFTED("arrival.drafted", "Avisar llegada: borradores"),
    ARRIVAL_SENT("arrival.sent", "Avisar llegada: mensajes enviados"),
    // 1.47.0 Ambient (docs/AMBIENT-CONTEXT.md): counts only, never keys, names or texts.
    AMBIENT_LEARNED("ambient.learned", "Ambient: acciones aprendidas por iniciativa propia"),
    AMBIENT_FROM_SUGGESTION("ambient.from_suggestion", "Ambient: acciones hechas desde una sugerencia (no cuentan como hábito)"),
    AMBIENT_ACCEPTED("ambient.accepted", "Ambient: sugerencias aceptadas"),
    AMBIENT_SNOOZED("ambient.snoozed", "Ambient: sugerencias descartadas por ahora"),
    AMBIENT_BLOCKED("ambient.blocked", "Ambient: sugerencias bloqueadas"),
    AMBIENT_STALE("ambient.stale", "Ambient: sugerencias que ya no valían al tocarlas"),
    AMBIENT_CACHE_HIT("ambient.cache_hit", "Ambient: sugerencias servidas desde la caché"),
    AMBIENT_COMPUTED("ambient.computed", "Ambient: sugerencias calculadas"),
    AMBIENT_RESET("ambient.reset", "Ambient: aprendizaje reiniciado"),
    // 1.47.0 Context: counts only, never the content or the entities.
    CONTEXT_RECEIVED("context.received", "Context: contenidos recibidos para entender"),
    CONTEXT_REJECTED("context.rejected", "Context: contenidos rechazados (formato, tamaño o permiso)"),
    CONTEXT_LOCAL("context.local", "Context: extracciones resueltas en el teléfono"),
    CONTEXT_AI("context.ai", "Context: extracciones con Gemini"),
    CONTEXT_AI_REUSED("context.ai_reused", "Context: extracciones reutilizadas sin llamar a la IA"),
    CONTEXT_AI_FAILED("context.ai_failed", "Context: extracciones con Gemini fallidas"),
    // 1.114.0 (docs/INTERPRETACION-HIBRIDA.md): Groq asked because Gemini was slow, not because it failed. Counts only.
    AI_PARALLEL_ASKED("ai.parallel.asked", "Consultas a Groq en paralelo porque Gemini tardaba"),
    AI_PARALLEL_WON("ai.parallel.won", "Consultas en paralelo en las que se usó la respuesta de Groq"),
    AI_CALL_USEFUL("ai.call.useful", "Llamadas a IA útiles (respondieron y se usaron)"),
    AI_CALL_RECEIVED("ai.call.received", "Llamadas a IA respondidas sin uso registrado"),
    AI_CALL_DISCARDED("ai.call.discarded", "Llamadas a IA descartadas (la respuesta no pasó la validación)"),
    AI_CALL_FAILED("ai.call.failed", "Llamadas a IA fallidas"),
    AI_CALL_CANCELLED("ai.call.cancelled", "Llamadas a IA canceladas (antes o después de responder)"),
    AI_CALL_WASTED("ai.call.wasted", "Llamadas a IA desperdiciadas (anticipadas y sin usar)"),
    CONTEXT_RESOLVED("context.resolved", "Context: referencias resueltas («eso», «ahí»)"),
    CONTEXT_AMBIGUOUS("context.ambiguous", "Context: referencias ambiguas, con aclaración"),
    CONTEXT_UNRESOLVED("context.unresolved", "Context: referencias sin dato que las resuelva"),
    CONTEXT_ACTION("context.action", "Context: acciones propuestas desde lo compartido"),
    CONTEXT_KEPT("context.kept", "Context: datos conservados en la memoria"),
    CONTEXT_FORGOTTEN("context.forgotten", "Context: datos borrados o vencidos de la memoria"),
    // 1.48.0 «Hasta que…» y «Guardá eso como…»: counts only, never names, places or texts.
    UNTIL_CONDITION("until.condition", "Hasta que: modos terminados por su condición"),
    UNTIL_CAP("until.cap", "Hasta que: modos terminados por el tope"),
    UNTIL_MANUAL("until.manual", "Hasta que: modos terminados a mano"),
    // 1.59.0 Insto Assurance (docs/ASSURANCE.md): how actions ended and what the recovery did. Counts only.
    ASSURANCE_VERIFIED("assurance.verified", "Acciones: efecto verificado"),
    ASSURANCE_DELEGATED("assurance.delegated", "Acciones: delegadas o no observables"),
    ASSURANCE_UNCERTAIN("assurance.uncertain", "Acciones: inciertas"),
    ASSURANCE_FAILED("assurance.failed", "Acciones: fallo confirmado"),
    ASSURANCE_RETRY_RECOVERED("assurance.retry_recovered", "Acciones: recuperadas con un reintento automático"),
    ASSURANCE_RETRY_EXHAUSTED("assurance.retry_exhausted", "Acciones: reintento automático agotado"),
    ASSURANCE_RETRY_AVOIDED("assurance.retry_avoided", "Acciones: reintentos evitados por riesgo de duplicar"),
    ASSURANCE_LATE_RESULT("assurance.late_result", "Acciones: resultados tardíos que no tocaron otro pedido"),
    ASSURANCE_PERSISTENCE_FAILED("assurance.persistence_failed", "Acciones: fallos al guardar antes o después del despacho"),
    ASSURANCE_VERIFY_SLOW("assurance.verify_slow", "Acciones: verificaciones de más de 2 s"),
    // 1.59.0 Insto Lab (docs/LAB.md). Counts only, never the texts.
    LAB_CASE_SAVED("lab.case_saved", "Laboratorio: casos guardados"),
    LAB_SIMULATED("lab.simulated", "Laboratorio: simulaciones sin efectos"),
    LAB_REGRESSION("lab.regression", "Laboratorio: regresiones detectadas"),
    ROUTINE_DEMONSTRATED("routine.demonstrated", "Rutinas guardadas con «guardá eso como…»"),
    // 1.73.0 (BackgroundScope.submit): the background queue. Times are added up in milliseconds, per day.
    BACKGROUND_TASKS("background.tasks", "Fondo: tareas ejecutadas"),
    BACKGROUND_WAIT_MS("background.wait_ms", "Fondo: espera total en la cola (ms)"),
    BACKGROUND_RUN_MS("background.run_ms", "Fondo: ejecución total (ms)"),
    BACKGROUND_SLOW_WAIT("background.slow_wait", "Fondo: tareas que esperaron más de 1 s"),
    BACKGROUND_MERGED("background.merged", "Fondo: tareas repetidas agrupadas"),
    BACKGROUND_OVERFLOW("background.overflow", "Fondo: tareas urgentes por encima de la capacidad de la cola"),
    BACKGROUND_REFUSED("background.refused", "Fondo: tareas no urgentes rechazadas (cola llena)"),
    ;

    companion object {
      fun of(id: String): Key? = entries.firstOrNull { it.id == id }
      val polls = listOf(POLL_PANEL, POLL_APP_OPENED, POLL_NOTIFICATION, POLL_DOORBELL, POLL_BACKUP)
      fun fallback(reason: com.example.speech.FallbackReason): Key = when (reason) {
        com.example.speech.FallbackReason.OFFLINE -> FALLBACK_OFFLINE
        com.example.speech.FallbackReason.CIRCUIT_OPEN -> FALLBACK_CIRCUIT
        com.example.speech.FallbackReason.TIMEOUT -> FALLBACK_TIMEOUT
        com.example.speech.FallbackReason.NETWORK -> FALLBACK_NETWORK
        com.example.speech.FallbackReason.QUOTA -> FALLBACK_QUOTA
        com.example.speech.FallbackReason.AUTH -> FALLBACK_AUTH
        com.example.speech.FallbackReason.SERVER -> FALLBACK_SERVER
        com.example.speech.FallbackReason.UNAVAILABLE -> FALLBACK_UNAVAILABLE
        com.example.speech.FallbackReason.INVALID_RESPONSE, com.example.speech.FallbackReason.REJECTED -> FALLBACK_RESPONSE
        com.example.speech.FallbackReason.NO_KEY -> FALLBACK_AUTH
        com.example.speech.FallbackReason.SELECTED -> TRANSCRIPTION_LOCAL_SELECTED
      }
    }
  }

  private val pending = ConcurrentHashMap<Key, AtomicLong>()

  fun add(key: Key, amount: Long = 1L) {
    // 1.85.0: a simulation (the routing lab) never counts as use.
    if (amount <= 0 || Simulation.running) return
    pending.getOrPut(key) { AtomicLong() }.addAndGet(amount)
  }

  /** Counts not yet on disk, without taking them. */
  fun peek(): Map<Key, Long> = pending.mapValues { it.value.get() }.filterValues { it > 0 }

  /** Takes the counts not yet on disk. */
  fun drain(): Map<Key, Long> = buildMap {
    pending.forEach { (key, value) -> value.getAndSet(0).takeIf { it > 0 }?.let { put(key, it) } }
  }

  /** Puts back counts that could not be written. */
  fun restore(counts: Map<Key, Long>) = counts.forEach { (key, amount) -> add(key, amount) }
}

/** Per-day totals of [LocalCounters], the last [MAX_DAYS] days. */
object LocalCounterDays {
  const val MAX_DAYS = 7

  data class Day(val day: String, val counts: Map<LocalCounters.Key, Long>)

  fun record(days: List<Day>, day: String, counts: Map<LocalCounters.Key, Long>): List<Day> {
    if (counts.isEmpty()) return days
    val today = days.firstOrNull { it.day == day } ?: Day(day, emptyMap())
    val merged = (today.counts.keys + counts.keys).associateWith { (today.counts[it] ?: 0L) + (counts[it] ?: 0L) }
    return (days.filter { it.day != day } + Day(day, merged)).sortedByDescending { it.day }.take(MAX_DAYS)
  }

  /** HTTP exchanges of the mailbox per poll, or null without polls. */
  /**
   * Ambient and Context in a few aggregate lines (1.47.0): acceptance and dismissal of suggestions, references
   * resolved, extractions reused instead of a new AI call. Only when there is something to divide.
   */
  fun effectiveness(day: Day): List<String> = buildList {
    fun n(key: LocalCounters.Key) = day.counts[key] ?: 0L
    fun pct(a: Long, b: Long) = "${(a * 100 / b)} %"
    val shown = n(LocalCounters.Key.HABIT_SHOWN)
    if (shown > 0) add("Sugerencias: ${pct(n(LocalCounters.Key.AMBIENT_ACCEPTED), shown)} aceptadas, " +
      "${pct(n(LocalCounters.Key.AMBIENT_SNOOZED) + n(LocalCounters.Key.AMBIENT_BLOCKED), shown)} descartadas")
    val references = n(LocalCounters.Key.CONTEXT_RESOLVED) + n(LocalCounters.Key.CONTEXT_AMBIGUOUS) + n(LocalCounters.Key.CONTEXT_UNRESOLVED)
    if (references > 0) add("Referencias: ${pct(n(LocalCounters.Key.CONTEXT_RESOLVED), references)} resueltas")
    val extractions = n(LocalCounters.Key.CONTEXT_AI) + n(LocalCounters.Key.CONTEXT_AI_REUSED)
    if (extractions > 0) add("Lecturas con IA reutilizadas: ${pct(n(LocalCounters.Key.CONTEXT_AI_REUSED), extractions)}")
  }

  fun exchangesPerPoll(day: Day): Double? {
    val polls = LocalCounters.Key.polls.sumOf { day.counts[it] ?: 0L }
    if (polls == 0L) return null
    return (day.counts[LocalCounters.Key.MAILBOX_HTTP] ?: 0L).toDouble() / polls
  }

  fun encode(days: List<Day>): String = JSONObject().put("days", JSONArray(days.map { day ->
    JSONObject().put("day", day.day).put("counts", JSONObject().apply { day.counts.forEach { (key, n) -> put(key.id, n) } })
  })).toString()

  fun decode(text: String): List<Day> {
    val days = JSONObject(text).optJSONArray("days") ?: return emptyList()
    return (0 until days.length()).map { index ->
      val o = days.getJSONObject(index)
      val counts = o.optJSONObject("counts") ?: JSONObject()
      Day(o.getString("day"), counts.keys().asSequence().mapNotNull { id ->
        LocalCounters.Key.of(id)?.let { it to counts.getLong(id) }
      }.toMap())
    }
  }
}
