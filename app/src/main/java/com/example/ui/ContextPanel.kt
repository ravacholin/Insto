package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import com.example.context.ContextEntity
import com.example.context.ContextExtractionClient
import com.example.context.ContextMemoryPolicy
import com.example.context.ContextMemoryStore
import com.example.context.ContextPrivacy
import com.example.context.ContextSession
import com.example.context.ContextSettings
import com.example.context.EntityOrigin
import com.example.context.EntityType
import com.example.context.LocalEntityExtractor
import com.example.context.Provenance
import com.example.context.ReferenceResolver
import com.example.context.SharedImage
import com.example.context.SharedTextContext
import com.example.context.Tier
import com.example.phone.LocalCounters
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.runCatchingCancellable
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A chip of what Insto understood from what was shown (1.47.0). [entityId] is null for «Leer con Gemini». */
data class ContextChip(val id: String, val label: String, val action: Action, val entityId: String?, val kept: Boolean = false) {
  enum class Action(val verb: String) {
    NAVIGATE("Cómo llegar"), CALENDAR("Agendar"), SAVE_CONTACT("Guardar contacto"), OPEN_LINK("Abrir"), READ_AI("Leer con Gemini"), CHOOSE("")
  }
}

/**
 * Insto Context on the panel (1.47.0), outside [MainViewModel] like the other coordinators: reads what was shared
 * with «Entender con Insto» (locally first, Gemini only when authorized), shows what it uses as discreet chips that
 * can be kept, discarded or corrected, keeps the immediate context ([ContextSession]) and, when allowed, the memory
 * ([ContextMemoryStore]), and resolves references for the request path ([resolve]). Off ([ContextSettings.enabled]),
 * every entry point is a no-op and the panel behaves as before.
 */
internal class ContextPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val state: () -> FloatingAssistantState,
  private val setState: (FloatingAssistantState) -> Unit,
  private val geminiReady: () -> Boolean,
  private val extractor: ContextExtractionClient,
  private val session: ContextSession = ContextSession.shared,
) {
  private val settings by lazy { ContextSettings(app) }
  /** The entities of the content on the panel now, and that content (text or image) while it is there. */
  private var current: List<String> = emptyList()
  private var text: SharedTextContext? = null
  private var image: SharedImage? = null
  private var sensitive = false
  private var job: Job? = null
  /** «¿Cuál dirección? 1) … 2) …»: the question waiting for an answer. */
  private var pending: ReferenceResolver.Resolution.Ambiguous? = null

  fun enabled(): Boolean = runCatching { settings.enabled() }.getOrDefault(false).also { on = it }

  /** The switch as last read off the main thread: the request path never reads a preference. */
  @Volatile private var on = false

  /** The panel opened: the switch and the memory are read off the main thread, so a request never waits for the disk. */
  fun warm() {
    scope.launch(Dispatchers.IO) {
      if (!enabled()) { session.clear(); return@launch }
      runCatching { ContextMemoryStore.all(app) }
    }
  }

  /** Shared or selected text: read on the phone; Gemini only if nothing came out, the text is long and it is allowed. */
  fun receiveText(context: SharedTextContext) {
    reset()
    if (!enabled()) return
    text = context
    sensitive = ContextPrivacy.sensitive(context.text)
    LocalCounters.add(LocalCounters.Key.CONTEXT_RECEIVED)
    val origin = if (context.source == SharedTextContext.Source.SELECTED) EntityOrigin.SELECTED else EntityOrigin.SHARED_TEXT
    job = scope.launch {
      val found = withContext(Dispatchers.Default) {
        runCatching { LocalEntityExtractor.extract(context.text, origin, System.currentTimeMillis()) }.getOrDefault(emptyList())
      }
      if (text !== context) return@launch
      if (found.isNotEmpty()) LocalCounters.add(LocalCounters.Key.CONTEXT_LOCAL)
      accept(found)
      if (found.isEmpty() && context.text.length >= LONG_TEXT && !sensitive && aiAllowed()) read(null, context.text, origin)
      else show()
    }
  }

  /** A shared image: nothing is read without Gemini, and Gemini only with the person's authorization. */
  fun receiveImage(shared: SharedImage) {
    reset()
    if (!enabled()) return
    image = shared
    LocalCounters.add(LocalCounters.Key.CONTEXT_RECEIVED)
    setState(state().copy(contextImage = true))
    if (aiAllowed()) job = scope.launch { read(shared, null, EntityOrigin.SHARED_IMAGE) } else show()
  }

  /** «Leer con Gemini» on this content only: the person's tap is the authorization. */
  fun readNow() {
    if (!enabled() || job?.isActive == true || !geminiReady()) return
    val shared = image
    val written = text
    if (shared == null && written == null || sensitive) return
    job = scope.launch {
      read(shared, written?.text, if (shared != null) EntityOrigin.SHARED_IMAGE else EntityOrigin.SHARED_TEXT)
    }
  }

  private fun aiAllowed() = runCatching { settings.ai() }.getOrDefault(false) && geminiReady()

  private suspend fun read(shared: SharedImage?, written: String?, origin: EntityOrigin) {
    setState(state().copy(contextReading = true, contextNote = null))
    val outcome = runCatchingCancellable { extractor.extract(written, shared, origin) }
      .getOrElse { ContextExtractionClient.Outcome.Failed("Gemini no respondió.") }
    if (shared != null && image !== shared || written != null && text?.text != written) return
    when (outcome) {
      is ContextExtractionClient.Outcome.Found -> {
        accept(outcome.entities)
        show(if (outcome.entities.isEmpty()) "No encontré direcciones, teléfonos, enlaces ni eventos." else null)
      }
      is ContextExtractionClient.Outcome.Failed -> show(outcome.message)
    }
  }

  private fun accept(found: List<ContextEntity>) {
    session.put(found)
    current = found.map { it.id }
    if (!sensitive && runCatching { settings.remember() }.getOrDefault(false)) {
      val episodic = found.filter(ContextMemoryPolicy::episodic)
      if (episodic.isNotEmpty()) scope.launch(Dispatchers.IO) { episodic.forEach { runCatching { ContextMemoryStore.keep(app, it, Tier.EPISODIC) } } }
    }
  }

  /** The chips: up to three actions on what was found, and «Leer con Gemini» when it could still help. */
  private fun show(note: String? = null) {
    val live = session.all().filter { it.id in current }
    val kept = ContextMemoryStore.cachedOrEmpty().map { it.identity }.toSet()
    val chips = live.mapNotNull { e ->
      val action = when (e.type) {
        EntityType.ADDRESS -> ContextChip.Action.NAVIGATE
        EntityType.EVENT -> ContextChip.Action.CALENDAR
        EntityType.PHONE -> ContextChip.Action.SAVE_CONTACT
        EntityType.LINK -> ContextChip.Action.OPEN_LINK
        else -> null
      } ?: return@mapNotNull null
      ContextChip(e.id, "${action.verb} · ${e.label()}", action, e.id, e.identity in kept)
    }.take(MAX_CHIPS).toMutableList()
    val unread = image != null && live.none { it.provenance == Provenance.INFERRED } ||
      text != null && live.isEmpty() && (text?.text?.length ?: 0) >= LONG_TEXT
    if (unread && !sensitive && geminiReady() && job?.isActive != true) chips += ContextChip("read", ContextChip.Action.READ_AI.verb, ContextChip.Action.READ_AI, null)
    val hint = note ?: if (image != null && live.isEmpty() && !geminiReady()) "Para leer imágenes necesito Gemini (Ajustes › Voz e IA)." else null
    setState(state().copy(contextChips = chips, contextReading = false, contextNote = hint))
  }

  /** The person removed the reference card or the panel ended: what it showed is no longer in view. */
  fun clear() {
    reset()
  }

  private fun reset() {
    job?.cancel(); job = null
    current.forEach(session::remove)
    current = emptyList(); text = null; image = null; sensitive = false; pending = null
    setState(state().copy(contextChips = emptyList(), contextImage = false, contextReading = false, contextNote = null))
  }

  /** The panel closed: the image's bytes go; the entities stay as the immediate context for some minutes. */
  fun detach() {
    job?.cancel(); job = null
    current = emptyList(); text = null; image = null; pending = null
  }

  // ------------------------------------------------------------------ the request path

  fun attachShared(read: com.example.context.SharedContentIntents.Read,
    replace: (SharedTextContext?, String?) -> Unit) {
    when (read) {
      is com.example.context.SharedContentIntents.Read.Image -> {
        if (!enabled()) {
          replace(null, "Activá Insto Context en Ajustes › Personal para que entienda imágenes.")
          return
        }
        replace(null, null)
        if (state().error == null) receiveImage(read.image)
      }
      is com.example.context.SharedContentIntents.Read.Refused -> {
        LocalCounters.add(LocalCounters.Key.CONTEXT_REJECTED)
        replace(null, read.message)
      }
      is com.example.context.SharedContentIntents.Read.Text -> replace(read.context, null)
    }
  }

  sealed interface Request {
    data class Resolved(val resolution: ReferenceResolver.Resolution) : Request
    data object ImageNeedsReference : Request
  }

  /** An existing choice precedes a fresh reference. An image in view limits unrelated requests. */
  suspend fun route(text: String, local: Boolean): Request? {
    val resolution = choose(text) ?: resolve(text)
    if (resolution != null) return Request.Resolved(resolution)
    return Request.ImageNeedsReference.takeIf { image != null && !local }
  }

  /** An event shown a moment ago that has not begun: a bare «recordame …» is about it ([ReferenceResolver.mentions]). */
  fun eventInView(): Boolean {
    val now = System.currentTimeMillis()
    return on && (job?.isActive == true || session.all().any { it.type == EntityType.EVENT && (it.begin ?: 0L) > now })
  }

  /**
   * A reference in [text] resolved, or null to let the usual path decide. In memory only (no disk, no network); if
   * an image is still being read and the request refers to it, waits for that reading (at most 10 s).
   */
  private suspend fun resolve(text: String): ReferenceResolver.Resolution? {
    if (!on) return null
    val reading = job?.isActive == true
    // Nothing in view and nothing kept: no reading at all, not even the marker's regex.
    if (!reading && session.isEmpty() && ContextMemoryStore.cachedOrEmpty().isEmpty()) return null
    val now = System.currentTimeMillis()
    val normalized = PhoneCommandParser.normalize(text)
    if (reading && ReferenceResolver.mentions(normalized, eventInView = true)) withTimeoutOrNull(10_000) { job?.join() }
    val immediate = session.all()
    val memory = ContextMemoryStore.cachedOrEmpty()
    if (immediate.isEmpty() && memory.isEmpty()) return null
    if (!ReferenceResolver.mentions(normalized, immediate.any { it.type == EntityType.EVENT && (it.begin ?: 0L) > now })) return null
    return runCatching { ReferenceResolver.resolve(text, immediate, memory, now, TimeZone.getDefault()) }.getOrNull()
  }

  /** «La primera», «2»: the answer to the pending question, or null (and the question is dropped). */
  private fun choose(text: String): ReferenceResolver.Resolution? {
    val question = pending ?: return null
    pending = null
    val index = PhoneCommandParser.choiceIndex(text) ?: return null
    return question.options.getOrNull(index)?.let { ReferenceResolver.choose(question, it, System.currentTimeMillis()) }
  }

  /** Renders the Context parts of a resolution. A command is returned to the usual review path. */
  fun present(resolution: ReferenceResolver.Resolution, review: (PhoneCommand) -> Unit, keepAudio: () -> Unit,
    retain: (String) -> Unit) {
    when (resolution) {
      is ReferenceResolver.Resolution.Command -> {
        used(resolution.entity, resolution.command)
        review(resolution.command)
      }
      is ReferenceResolver.Resolution.Handoff -> showResolution(handoff(resolution))
      is ReferenceResolver.Resolution.Ambiguous -> {
        ask(resolution)
        keepAudio()
        showResolution(resolution.prompt)
      }
      is ReferenceResolver.Resolution.Missing -> {
        unresolved()
        retain(resolution.message)
      }
    }
  }

  private fun showResolution(message: String) =
    setState(state().copy(mode = FloatingMode.IDLE, text = "", status = message, error = null))

  fun ask(question: ReferenceResolver.Resolution.Ambiguous) {
    pending = question
    LocalCounters.add(LocalCounters.Key.CONTEXT_AMBIGUOUS)
    setState(state().copy(contextChips = question.options.mapIndexed { i, e ->
      ContextChip("choose:$i", "${i + 1}) ${e.label()}", ContextChip.Action.CHOOSE, e.id)
    }))
  }

  /** A chip: the proposal for that entity, built like a resolved reference (the review is the view model's). */
  fun tap(chip: ContextChip): ReferenceResolver.Resolution? {
    if (chip.action == ContextChip.Action.READ_AI) { readNow(); return null }
    val now = System.currentTimeMillis()
    if (chip.action == ContextChip.Action.CHOOSE) {
      val question = pending ?: return null
      pending = null
      return question.options.firstOrNull { it.id == chip.entityId }?.let { ReferenceResolver.choose(question, it, now) }
    }
    val entity = entity(chip.entityId) ?: return null
    val intent = when (chip.action) {
      ContextChip.Action.NAVIGATE -> ReferenceResolver.Intent.NAVIGATE
      ContextChip.Action.CALENDAR -> ReferenceResolver.Intent.CALENDAR
      ContextChip.Action.SAVE_CONTACT -> ReferenceResolver.Intent.SAVE_CONTACT
      else -> ReferenceResolver.Intent.OPEN_LINK
    }
    return ReferenceResolver.build(intent, entity, now, TimeZone.getDefault(), null)
  }

  private fun entity(id: String?): ContextEntity? =
    id?.let { (session.all() + ContextMemoryStore.cachedOrEmpty()).firstOrNull { e -> e.id == it } }

  /**
   * A proposal from the context goes to the review: the context stays alive for the next turns, the panel says
   * discreetly what it used, and Ambient will not learn it as a habit.
   */
  fun used(entity: ContextEntity, command: PhoneCommand?) {
    session.touch()
    LocalCounters.add(LocalCounters.Key.CONTEXT_RESOLVED)
    LocalCounters.add(LocalCounters.Key.CONTEXT_ACTION)
    command?.let { com.example.ambient.AmbientStore.fromContext(it) }
    val from = if (entity.tier == Tier.IMMEDIATE) entity.origin.label else "lo que guardé"
    setState(state().copy(contextNote = "Usé «${entity.label()}» ($from).", contextChips = state().contextChips.filter { it.action != ContextChip.Action.CHOOSE }))
  }

  fun unresolved() = LocalCounters.add(LocalCounters.Key.CONTEXT_UNRESOLVED)

  /**
   * A contact or a link: a draft the person completes in Contactos or the browser. Only http(s) links; nothing is
   * saved or sent from here.
   */
  fun handoff(resolution: ReferenceResolver.Resolution.Handoff): String {
    val e = resolution.entity
    used(e, null)
    val intent = when (resolution.intent) {
      ReferenceResolver.Intent.SAVE_CONTACT -> Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
        .putExtra(ContactsContract.Intents.Insert.PHONE, e.value).apply { e.name?.let { putExtra(ContactsContract.Intents.Insert.NAME, it) } }
      else -> {
        val uri = Uri.parse(e.value)
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return "Ese enlace no es una página web; no lo abro."
        Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
      }
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { app.startActivity(intent) }.fold(
      onSuccess = {
        if (resolution.intent == ReferenceResolver.Intent.SAVE_CONTACT) "Abrí Contactos con «${e.label()}»: revisalo y guardalo ahí."
        else "Abrí «${e.label()}»."
      },
      onFailure = { "No encontré una app para eso." },
    )
  }

  // ------------------------------------------------------------------ keep, discard, correct

  /** «Conservar» (or «Olvidar» if it is kept): the person's explicit decision, never automatic. */
  fun keep(chip: ContextChip) {
    val entity = entity(chip.entityId) ?: return
    scope.launch {
      withContext(Dispatchers.IO) {
        runCatching {
          if (chip.kept) ContextMemoryStore.all(app).firstOrNull { it.identity == entity.identity }?.let { ContextMemoryStore.forget(app, it.id) }
          else ContextMemoryStore.keep(app, entity, Tier.DELIBERATE)
        }
      }
      show(if (chip.kept) "Lo olvidé." else "Lo guardo hasta que lo borres (Ajustes › Insto Context).")
    }
  }

  /** «Descartar»: Insto stops using it now. */
  fun discard(chip: ContextChip) {
    chip.entityId?.let(session::remove)
    current = current - listOfNotNull(chip.entityId).toSet()
    show()
  }

  /** «Corregir»: the person's value wins, and is trusted. */
  fun correct(chip: ContextChip, value: String) {
    val entity = entity(chip.entityId) ?: return
    val corrected = ContextMemoryPolicy.correct(entity, value, System.currentTimeMillis())
    if (corrected == null) { show("Eso no parece ${entity.type.noun}. No lo cambié."); return }
    session.replace(corrected)
    if (entity.tier != Tier.IMMEDIATE) scope.launch(Dispatchers.IO) { runCatching { ContextMemoryStore.replace(app, corrected) } }
    show("Corregido.")
  }

  private companion object {
    const val MAX_CHIPS = 3
    /** A text this long with nothing found may still hold something Gemini can read. */
    const val LONG_TEXT = 80
  }
}
