package com.example.backup

/**
 * Every place Insto keeps data (1.20.0), classified for the backup. A test reads the sources and fails when a stored
 * file, preference key, DataStore or SharedPreferences appears that is not listed here, so a new setting cannot be
 * forgotten by the backup silently. See docs/releases/Insto-1.20.0.md, «Inventario de backup».
 */
object BackupInventory {
  enum class Kind { FILE, DATASTORE, DATASTORE_KEY, SHARED_PREFERENCES, SQLITE, KEYSTORE, DIRECTORY, EXTERNAL }

  enum class Class(val label: String) {
    CONFIG("configuración exportable"),
    ANDROID_BACKUP_ONLY("configuración incluida solo en la copia de Android"),
    SECRET("secreto exportable (solo en la copia completa)"),
    DEVICE_BOUND("vinculado a este teléfono: se genera de nuevo"),
    TRANSIENT("estado operativo transitorio"),
    HISTORY("historial"),
    NOT_EXPORTABLE("no exportable por seguridad"),
  }

  data class Item(val name: String, val kind: Kind, val cls: Class, val category: BackupCategory?, val note: String)

  private fun f(name: String, cls: Class, category: BackupCategory?, note: String) = Item(name, Kind.FILE, cls, category, note)
  private fun k(name: String, cls: Class, category: BackupCategory?, note: String) = Item(name, Kind.DATASTORE_KEY, cls, category, note)

  val items: List<Item> = listOf(
    // Providers
    f("groq-key.enc", Class.SECRET, BackupCategory.CREDENTIALS, "clave de Groq, cifrada con el Keystore; se vuelve a cifrar en el destino"),
    f("gemini-key.enc", Class.SECRET, BackupCategory.CREDENTIALS, "clave de Gemini, cifrada con el Keystore; se vuelve a cifrar en el destino"),
    f("gemini-enabled", Class.CONFIG, BackupCategory.CREDENTIALS, "Gemini Decisions"),
    f("gemini-local-choice", Class.CONFIG, BackupCategory.CREDENTIALS, "«seguir en local»"),
    Item("insto.groq.personal.v1", Kind.KEYSTORE, Class.NOT_EXPORTABLE, null, "clave del Android Keystore que cifra la de Groq"),
    Item("insto.gemini.personal.v1", Kind.KEYSTORE, Class.NOT_EXPORTABLE, null, "clave del Android Keystore que cifra la de Gemini"),
    // Assistant
    Item("ping_assist_prefs", Kind.DATASTORE, Class.CONFIG, BackupCategory.ASSISTANT, "preferencias del asistente (nombre histórico)"),
    Item("assistant_routing", Kind.SHARED_PREFERENCES, Class.ANDROID_BACKUP_ONLY, null,
      "palabras de envío directo a Instinct y alias de consultas del clima"),
    k("contact_name", Class.CONFIG, BackupCategory.ASSISTANT, "contacto de Instinct"),
    k("contact_phone", Class.CONFIG, BackupCategory.ASSISTANT, "contacto de Instinct"),
    k("driving_contact_name", Class.CONFIG, BackupCategory.ASSISTANT, "contacto de conducción"),
    k("driving_contact_phone", Class.CONFIG, BackupCategory.ASSISTANT, "contacto de conducción"),
    k("activation_mode", Class.CONFIG, BackupCategory.ASSISTANT, "modo de activación"),
    k("orb_hold_behavior", Class.CONFIG, BackupCategory.ASSISTANT, "botón principal"),
    k("whatsapp_flavor", Class.CONFIG, BackupCategory.ASSISTANT, "WhatsApp preferido"),
    k("voice_recording_mode", Class.CONFIG, BackupCategory.ASSISTANT, "modo de grabación"),
    k("volume_key_trigger", Class.CONFIG, BackupCategory.ASSISTANT, "teclas de volumen"),
    k("floating_pill_mode", Class.CONFIG, BackupCategory.ASSISTANT, "botón flotante"),
    k("eyes_free_cues", Class.CONFIG, BackupCategory.ASSISTANT, "señales sonoras"),
    k("boomerang_return", Class.CONFIG, BackupCategory.ASSISTANT, "volver a la app anterior"),
    k("car_bt_auto_voice", Class.CONFIG, BackupCategory.ASSISTANT, "voz en el auto"),
    k("night_window_enabled", Class.CONFIG, BackupCategory.ASSISTANT, "horario nocturno"),
    k("night_start_hour", Class.CONFIG, BackupCategory.ASSISTANT, "horario nocturno"),
    k("night_end_hour", Class.CONFIG, BackupCategory.ASSISTANT, "horario nocturno"),
    k("groq_vocabulary", Class.CONFIG, BackupCategory.ASSISTANT, "vocabulario de Groq"),
    k("groq_pinned_contact_hints", Class.CONFIG, BackupCategory.ASSISTANT, "vocabulario de Groq"),
    k("open_keyboard_with_assistant", Class.CONFIG, BackupCategory.ASSISTANT, "abrir teclado con el asistente"),
    k("early_transcription", Class.CONFIG, BackupCategory.ASSISTANT, "transcripción anticipada"),
    k("local_transcription_fallback", Class.CONFIG, BackupCategory.ASSISTANT,
      "«Usar reconocimiento local si Groq falla»; el modelo de Vosk (vosk) no viaja"),
    k("mic_prompted_once", Class.TRANSIENT, null, "si ya se pidió el micrófono en este teléfono"),
    k("recent_logs_json", Class.HISTORY, null, "actividad reciente"),
    Item("learned_phrases", Kind.DATASTORE, Class.CONFIG, BackupCategory.PHRASES, "frases y estructuras aprendidas, con su interruptor"),
    Item("saved_places", Kind.SHARED_PREFERENCES, Class.CONFIG, BackupCategory.PLACES, "casa y trabajo"),
    f("app-shortcuts.json", Class.CONFIG, BackupCategory.SHORTCUTS, "alias, favoritos y habilitación; catálogo y autorizaciones quedan en el teléfono"),
    f("omniremote-aliases.json", Class.DEVICE_BOUND, null, "alias asociados a los identificadores locales de Omniremote"),
    f("configured-routines-state.json", Class.CONFIG, BackupCategory.ROUTINES, "rutinas y sus accesos rápidos"),
    f("configured-routines-state.json.previous", Class.DEVICE_BOUND, null, "última copia local válida de rutinas y accesos"),
    f("configured-routines.json", Class.DEVICE_BOUND, null, "archivo legado de rutinas, conservado para la migración"),
    f("quick-actions.json", Class.DEVICE_BOUND, null, "archivo legado de accesos rápidos, conservado para la migración"),
    f("speculation-policy.json", Class.DEVICE_BOUND, null,
      "evidencia de las operaciones anticipadas: describe la red y los proveedores de este teléfono, no un ajuste"),
    f("missed-requests.json", Class.HISTORY, null,
      "«Lo que no entendí»: pedidos sin resolver de los últimos 7 días, en noBackupFilesDir; nunca sale del teléfono"),
    Item("screen_context", Kind.SHARED_PREFERENCES, Class.DEVICE_BOUND, null,
      "captura automática y exclusiones de captura del teléfono"),
    f("screen-actions-metrics.json", Class.TRANSIENT, null, "archivo legado de Insto Mira que se limpia al iniciar"),
    Item("instinct_screenshots", Kind.DIRECTORY, Class.TRANSIENT, null,
      "caché: JPEG de una captura enviada a Instinct, hasta que WhatsApp la confirma o vence el plazo de entrega"),
    Item("insto_floating_pill", Kind.SHARED_PREFERENCES, Class.DEVICE_BOUND, null,
      "lado y altura de la pill flotante, relativos a la pantalla de este teléfono"),
    // «Callar alarma con la voz» (1.25.0): nothing travels in a backup; it needs this phone's model and permissions.
    f("alarm-voice-enabled", Class.DEVICE_BOUND, null, "«Callar alarma con la voz»: se activa a mano en cada teléfono, con su modelo"),
    f("alarm-voice.properties", Class.DEVICE_BOUND, null, "palabras, ventana de escucha, volumen y modo diagnóstico de la función"),
    f("alarm-voice-volume-original", Class.TRANSIENT, null, "volumen de alarma a restaurar si el proceso murió mientras escuchaba"),
    f("alarm-voice-last-clock.properties", Class.TRANSIENT, null, "diagnóstico: última notificación de reloj (paquete, categoría, botones)"),
    f("alarm-voice-log.txt", Class.HISTORY, null, "registro local de la función: detectada, estrategia, cómo terminó"),
    Item("vosk", Kind.DIRECTORY, Class.DEVICE_BOUND, null, "modelo de voz de Vosk descargado; se baja de nuevo en cada teléfono"),
    // Instinct
    f("instinct-proposals-enabled", Class.CONFIG, BackupCategory.INSTINCT, "«Recibir órdenes»: se restaura apagado y se pide reactivar"),
    f("instinct-proposals-reply-mode", Class.CONFIG, BackupCategory.INSTINCT, "«Responderle a Instinct»"),
    f("instinct-proposals-ack-channel", Class.CONFIG, BackupCategory.INSTINCT, "canal de estados y acuses"),
    f("instinct-proposals-ask-first", Class.CONFIG, BackupCategory.INSTINCT, "ajuste de 1.15.0, migrado a la autonomía"),
    f("instinct-question-lock-screen", Class.CONFIG, BackupCategory.INSTINCT, "visibilidad de preguntas en la pantalla bloqueada"),
    f("instinct-autonomy.json", Class.CONFIG, BackupCategory.INSTINCT, "autonomía por categoría (incluye Preguntas), horas de silencio y su excepción"),
    f("instinct-calendar-access.json", Class.DEVICE_BOUND, null, "autorizaciones locales de lectura y escritura por id de calendario"),
    f("instinct-routines.json", Class.CONFIG, BackupCategory.INSTINCT, "rutinas que Instinct puede ejecutar"),
    f("instinct-log-url", Class.CONFIG, BackupCategory.INSTINCT, "URL completa del Apps Script"),
    f("instinct-log-token", Class.SECRET, BackupCategory.INSTINCT, "token de la bitácora"),
    f("instinct-mailbox-enabled", Class.CONFIG, BackupCategory.INSTINCT, "buzón: se restaura apagado y se pide reactivar"),
    f("instinct-mailbox-key", Class.SECRET, BackupCategory.INSTINCT, "clave HMAC-SHA256 del buzón"),
    f("instinct-mailbox-accept", Class.CONFIG, BackupCategory.INSTINCT, "«Aceptar órdenes de»"),
    f("instinct-whatsapp-cap", Class.CONFIG, BackupCategory.INSTINCT, "tope de WhatsApp sin firma"),
    f("instinct-mailbox-interval", Class.CONFIG, BackupCategory.INSTINCT, "intervalo del sondeo"),
    f("instinct-doorbell-enabled", Class.CONFIG, BackupCategory.INSTINCT, "timbre: se restaura apagado y se registra de nuevo al reactivar"),
    f("instinct-doorbell-with-order", Class.CONFIG, BackupCategory.INSTINCT, "modalidad: orden cifrada dentro del timbre"),
    f("instinct-doorbell-distributor", Class.CONFIG, BackupCategory.INSTINCT, "distribuidor UnifiedPush elegido"),
    f("instinct-scheduled.json", Class.CONFIG, BackupCategory.INSTINCT, "solo las recurrentes, como definición; nunca una orden única consumida o vencida"),
    f("instinct-doorbell-endpoint", Class.DEVICE_BOUND, null, "endpoint de este teléfono: el nuevo se registra y se le avisa al script"),
    f("instinct-doorbell-sealed", Class.DEVICE_BOUND, null, "timbre cifrado para las claves de este teléfono: se regenera"),
    f("instinct-doorbell-state.json", Class.DEVICE_BOUND, null, "registro, token del conector, confirmaciones del script y diagnóstico"),
    Item("unifiedpush-connector", Kind.EXTERNAL, Class.DEVICE_BOUND, null, "base de datos de la biblioteca UnifiedPush y claves Web Push en el Keystore"),
    f("instinct-executions.db", Class.HISTORY, null, "diario de ejecución: nunca se importa como trabajo pendiente"),
    Item("instinct-executions.db:plans", Kind.SQLITE, Class.CONFIG, BackupCategory.INSTINCT,
      "solo planes portables todavía sin efectos, con nueva validación al reactivar"),
    Item("instinct-executions.db:instinct_clock", Kind.SQLITE, Class.DEVICE_BOUND, null,
      "alarmas y temporizadores de Insto programados en este teléfono"),
    Item("instinct-executions.db:context_rules", Kind.SQLITE, Class.CONFIG, BackupCategory.INSTINCT,
      "definiciones, estado de activación y vencimiento original, con reactivación explícita; los recordatorios " +
        "de la persona («recordame … cuando …») van en la categoría Recordatorios"),
    Item("instinct-executions.db:preguntas-pendientes", Kind.SQLITE, Class.TRANSIENT, null,
      "preguntas pendientes y respuestas todavía sin confirmar por la bitácora, dentro del diario"),
    f("instinct-trust.json", Class.HISTORY, null, "contadores del ajuste adaptativo"),
    f("instinct-mailbox-seen.json", Class.TRANSIENT, null, "ids vistos de 1.19.0 (migrados al diario)"),
    f("instinct-push-inbox.json", Class.TRANSIENT, null, "cola de recepción push"),
    f("instinct-outbox.json", Class.TRANSIENT, null, "acuses y respuestas esperando enviarse a la bitácora"),
    f("instinct-log-status", Class.TRANSIENT, null, "último resultado de la bitácora"),
    f("instinct-mailbox-status.json", Class.TRANSIENT, null, "último sondeo"),
    f("instinct-catalog-last.json", Class.TRANSIENT, null, "último catálogo publicado"),
    f("instinct-state-last.json", Class.TRANSIENT, null, "último estado publicado"),
    f("instinct-routine-workflow.json", Class.TRANSIENT, null, "rutina en curso"),
    f("capability-health.json", Class.TRANSIENT, null, "evidencia operativa local, sin datos personales"),
    f("capability-health-boot", Class.TRANSIENT, null, "generación local del arranque"),
    f("instinct-readiness-needed.json", Class.TRANSIENT, null, "permisos que una orden necesitó en este teléfono"),
    f("instinct-reactivation.json", Class.TRANSIENT, null, "pedido de reactivación después de restaurar"),
    // Other state
    f("temporary-phone-mode.json", Class.TRANSIENT, null, "modo temporal activo"),
    f("weather-location.json", Class.DEVICE_BOUND, null, "ubicación meteorológica, modo activo y últimas lecturas privadas de este teléfono"),
    f("phone-workflow.json", Class.TRANSIENT, null, "secuencia en curso del panel"),
    f("autosend-metrics.json", Class.HISTORY, null, "métricas del envío automático"),
    f("local-counters.json", Class.HISTORY, null, "contadores locales por día: eventos de accesibilidad y sondeos del buzón"),
    f("voice-latency.json", Class.HISTORY, null, "latencia de voz por día y etapa: solo duraciones"),
    Item("voice_notes", Kind.DIRECTORY, Class.TRANSIENT, null, "caché: notas de voz grabadas mientras se envían"),
    f("restore-in-progress.json", Class.TRANSIENT, null, "marca de restauración interrumpida"),
    Item("captures", Kind.DIRECTORY, Class.NOT_EXPORTABLE, null, "fotos, videos y audios capturados"),
  )

  fun named(name: String): Item? = items.firstOrNull { it.name == name }
}
