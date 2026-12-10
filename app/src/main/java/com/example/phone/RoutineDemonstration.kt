package com.example.phone

import java.util.TimeZone

/**
 * «Guardá eso como modo cine» (1.48.0): a routine built from what the person just did on the panel. «Eso» is read from
 * the panel's history ([PanelHistory], only what [PanelHistoryPolicy.recordable] keeps), shown step by step to confirm,
 * and saved in the configured routines ([ConfiguredRoutineStore], [RoutineOrigin.USER_DEMONSTRATED]). Pure, except
 * [save] and [update], which only write that store.
 */
object RoutineDemonstration {
  /** «Eso»: the actions finished in the last 10 minutes… */
  const val WINDOW_MILLIS = 10 * 60_000L
  /** …8 at most. */
  const val MAX_STEPS = 8
  const val MAX_NAME = 60
  const val MAX_ROUTINES = 50

  const val NOTHING = "No hice nada en los últimos minutos para guardar."

  /** One step of the draft. [excluded]: why it does not go in (shown crossed out); null when it can. */
  data class Step(val command: PhoneCommand, val label: String, val excluded: String? = null) {
    val included: Boolean get() = excluded == null
  }

  /**
   * The draft from [entries] (the history, any order) at [now]: what finished well in the last [WINDOW_MILLIS], in the
   * order it was done; the same command several times in a row counts once (the last); then the last [MAX_STEPS].
   */
  fun select(entries: List<PanelHistory.Entry>, now: Long, zone: TimeZone = TimeZone.getDefault()): List<Step> {
    val done = entries.filter { it.at in (now - WINDOW_MILLIS)..now && ActionRepeatPolicy.finished(it) && PanelHistoryPolicy.recordable(it.command) }
      .sortedBy { it.at }
    val grouped = ArrayList<PanelHistory.Entry>()
    for (entry in done) {
      if (grouped.lastOrNull()?.command == entry.command) grouped[grouped.lastIndex] = entry else grouped += entry
    }
    return grouped.takeLast(MAX_STEPS).map { step(it.command, now, zone) }
  }

  /** A step as the routine would run it later: only what runs the same any day ([PanelHistoryPolicy.Replay.Run]). */
  fun step(command: PhoneCommand, now: Long, zone: TimeZone = TimeZone.getDefault()): Step {
    val reason = when {
      UntilParser.carries(command) -> "termina cuando pasa algo"
      WorkflowRunner.isWeatherQuery(command) -> "es una consulta del clima"
      else -> when (PanelHistoryPolicy.replay(command, now, zone)) {
        is PanelHistoryPolicy.Replay.Run -> null
        is PanelHistoryPolicy.Replay.Review -> if (command is PhoneCommand.Alarm && command.date == null) "es una alarma: podría duplicarse"
          else "tiene hora fija"
        is PanelHistoryPolicy.Replay.Stale -> "ya pasó"
      }
    }
    return Step(command, CompoundChainPolicy.label(command), reason)
  }

  /** The key a name is compared by: the canonical request, as the panel reads what is said. */
  fun key(name: String): String = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(name)).trim()

  /** «"Modo cine".» → «Modo cine». */
  fun clean(name: String): String = name.trim().trimEnd('.', '!', '?', ',').trim()
    .removeSurrounding("\"").removeSurrounding("«", "»").removeSurrounding("“", "”").trim().replace(Regex("\\s+"), " ")

  private val controls = setOf("si", "no", "dale", "ok", "cancelar", "cancela", "confirmar", "listo", "basta", "nada", "otra vez")

  /**
   * Why [name] cannot be a routine's name; null when it can. The same rule as the phrases the person teaches
   * ([com.example.data.PhraseTeaching]): never words that already mean another action ([meaning], the usual grammar),
   * a learned phrase ([learned]) or a scene ([scenes], their keys). [replacing]: the key of the routine being replaced,
   * whose own name is not a collision.
   */
  fun nameProblem(name: String, scenes: Collection<String>, meaning: (String) -> PhoneRoute, learned: (String) -> Boolean,
    replacing: String? = null): String? {
    val clean = clean(name)
    if (clean.isEmpty()) return "Decime un nombre para la rutina."
    if (clean.length > MAX_NAME) return "Usá un nombre más corto, de hasta $MAX_NAME letras."
    val key = key(clean)
    if (key.isEmpty() || key in controls) return "«$clean» es una palabra de control de Insto. Elegí otro nombre."
    if (SceneParser.key(clean) in scenes) return "Ya tenés una escena «${SceneText.title(clean)}». Elegí otro nombre."
    if (learned(clean)) return "«$clean» ya es una frase aprendida. Elegí otro nombre."
    return when (val route = meaning(clean)) {
      is PhoneRoute.Local -> {
        val own = route.command is PhoneCommand.Platform && route.command.action == PlatformAction.ROUTINE_RUN &&
          route.command.argument?.let(::key) == key && (replacing == null || replacing == key)
        if (own) null else "«$clean» ya significa otra cosa: ${CompoundChainPolicy.label(route.command)}. Elegí otro nombre."
      }
      is PhoneRoute.Clarify -> "«$clean» ya es un pedido de Insto. Elegí otro nombre."
      else -> null
    }
  }

  sealed interface Saved {
    data class Done(val routine: ConfiguredRoutine) : Saved
    /** A routine with that name exists: «Ya tenés “modo cine”. ¿Reemplazarla?». */
    data class Exists(val name: String) : Saved
    data class Refused(val message: String) : Saved
  }

  /**
   * Saves [commands] as [name] in [store], under its lock. An existing routine with that name is replaced only with
   * [replace] (it keeps its identity, so a quick mark stays; Instinct's grant goes off by itself, since its steps
   * changed). Never enabled for Instinct here.
   */
  fun save(store: ConfiguredRoutineStore, name: String, commands: List<PhoneCommand>, replace: Boolean): Saved =
    synchronized(ConfiguredRoutineStore.LOCK) {
      val clean = clean(name)
      if (commands.isEmpty()) return Saved.Refused("Marcá al menos un paso.")
      val snapshot = runCatching { store.readState() }.getOrElse { return Saved.Refused("No pude leer las rutinas guardadas.") }
      val existing = snapshot.routines.firstOrNull { PhoneCommandParser.normalize(it.name) == PhoneCommandParser.normalize(clean) }
      if (existing != null && !replace) return Saved.Exists(existing.name)
      if (existing == null && snapshot.routines.size >= MAX_ROUTINES)
        return Saved.Refused("Ya hay $MAX_ROUTINES rutinas y accesos. Borrá alguno primero.")
      val routine = ConfiguredRoutine(clean, commands.take(MAX_STEPS), existing?.id ?: java.util.UUID.randomUUID().toString(),
        RoutineOrigin.USER_DEMONSTRATED)
      val routines = if (existing == null) snapshot.routines + routine else snapshot.routines.map { if (it.id == existing.id) routine else it }
      runCatching { store.replace(snapshot.copy(routines = routines)) }.getOrElse { return Saved.Refused("No pude guardar la rutina.") }
      Saved.Done(routine)
    }

  /** Changes one demonstrated routine ([change] null deletes it); false when it is gone or the write failed. */
  fun update(store: ConfiguredRoutineStore, id: String, change: (ConfiguredRoutine) -> ConfiguredRoutine?): Boolean =
    synchronized(ConfiguredRoutineStore.LOCK) {
      runCatching {
        val snapshot = store.readState()
        val routine = snapshot.routines.firstOrNull { it.id == id && it.origin == RoutineOrigin.USER_DEMONSTRATED } ?: return false
        val next = change(routine)
        if (next != null && next.commands.isEmpty()) return false
        val routines = if (next == null) snapshot.routines.filterNot { it.id == id } else snapshot.routines.map { if (it.id == id) next else it }
        store.replace(snapshot.copy(routines = routines))
        true
      }.getOrDefault(false)
    }

  /** The demonstrated routines, for Ajustes and the voice grammar. */
  fun demonstrated(store: ConfiguredRoutineStore): List<ConfiguredRoutine> =
    runCatching { demonstratedStrict(store) }.getOrDefault(emptyList())

  internal fun demonstratedStrict(store: ConfiguredRoutineStore): List<ConfiguredRoutine> =
    store.read().filter { it.origin == RoutineOrigin.USER_DEMONSTRATED }
}

/** What «guardá eso como…» and «borrá la rutina…» ask for. */
sealed interface RoutineVoiceRequest {
  data class Save(val name: String) : RoutineVoiceRequest
  data class Delete(val name: String) : RoutineVoiceRequest
}

/**
 * The voice side (1.48.0), read on the phone, never by a model: «guardá eso como modo cine», «guardá lo que hice como
 * llegué», «acordate de esto como modo lectura», «borrá la rutina modo cine»; and calling a saved routine by its name
 * («modo cine», «activá modo cine»). Only the names that exist ([names]) answer, with the same discipline as
 * [SceneParser]: the whole canonical request, nothing guessed.
 */
object RoutineVoice {
  /** The demonstrated routines on this phone: key → name. Set from the store ([RoutineVoiceNames]); empty in tests. */
  @Volatile var names: Map<String, String> = emptyMap()

  private val save = Regex("^(?:(?:che|dale|bueno) )?(?:guarda|guardame|guardalo|acordate de|acordate|grava|graba|recorda) " +
    "(?:eso|esto|todo eso|todo esto|lo que hice|lo que acabo de hacer|lo que hice recien|lo ultimo que hice|lo de recien) " +
    "(?:recien )?como (?:la rutina |rutina )?(.+)$")
  private val delete = Regex("^(?:borra|borrame|elimina|eliminame|quita|saca) (?:la )?rutina (.+)$")
  private val call = Regex("^(?:(?:activa|activame|pone|poneme|hace|haceme|ejecuta|corre|arranca|inicia)(?: la rutina| el| la)? |rutina )?(.+)$")

  fun request(text: String): RoutineVoiceRequest? {
    val folded = FoldedRequest.of(text)
    save.matchEntire(folded.text.trimEnd('.', '!', '?'))?.let { m ->
      return RoutineVoiceRequest.Save(RoutineDemonstration.clean(folded.capture(m, 1)))
    }
    delete.matchEntire(folded.text.trimEnd('.', '!', '?'))?.let { m ->
      return RoutineVoiceRequest.Delete(RoutineDemonstration.clean(folded.capture(m, 1)))
    }
    return null
  }

  /** «Modo cine», «activá modo cine», «ejecutá la rutina modo cine»: a saved routine by its whole name. */
  fun parse(s: String, names: Map<String, String> = this.names): PhoneRoute? {
    if (names.isEmpty()) return null
    val text = s.trim()
    names[text]?.let { return run(it) }
    val target = call.matchEntire(text)?.groupValues?.get(1)?.trim() ?: return null
    return names[target]?.let(::run)
  }

  private fun run(name: String) = PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, name))

  /** The grammar's names from [routines] (only the demonstrated ones). */
  fun publish(routines: List<ConfiguredRoutine>) {
    names = routines.filter { it.origin == RoutineOrigin.USER_DEMONSTRATED }.associate { RoutineDemonstration.key(it.name) to it.name }
  }
}
