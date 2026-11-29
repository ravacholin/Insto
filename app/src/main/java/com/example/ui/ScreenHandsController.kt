package com.example.ui

import com.example.assist.Mark
import com.example.assist.MarkType
import com.example.assist.Risk
import com.example.assist.ScreenActionMetrics
import com.example.assist.ScreenActuator
import com.example.assist.ScreenForbidden
import com.example.assist.ScreenHands
import com.example.assist.ScreenLabels
import com.example.assist.ScreenLoop
import com.example.assist.ScreenMarks
import com.example.assist.ScreenPlan
import com.example.assist.ScreenPlanner
import com.example.assist.ScreenVerb
import com.example.assist.ScreenVerbs
import com.example.context.HandsMode
import com.example.context.ScreenContext
import com.example.context.ScreenEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** What the panel shows of «manos». In memory only; [toString] never carries labels or text. */
data class HandsUi(
  /** Marks are on screen and the panel is the compact bar. */
  val active: Boolean = false,
  val marks: Int = 0,
  val appLabel: String? = null,
  val message: String? = null,
  /** A step waiting for «Confirmar»: what it does, exactly, and why when it came from the planner. */
  val pending: Pending? = null,
  /** Several marks match a label: their numbers, highlighted, waiting for one. */
  val choices: List<Int> = emptyList(),
  val working: Boolean = false,
  /** «Hacé que…» running: step number of [ScreenLoop.MAX_STEPS]. */
  val planStep: Int = 0,
  /** «Insto hizo: tocó "Aceptar" en Chrome», newest last, at most five. */
  val log: List<String> = emptyList(),
) {
  data class Pending(val description: String, val text: String?, val reason: String?, val high: Boolean) {
    override fun toString() = "Pending(high=$high, textChars=${text?.length ?: 0})"
  }
  override fun toString() = "HandsUi(active=$active, marks=$marks, pending=${pending != null}, choices=${choices.size}, plan=$planStep)"
}

/**
 * «Manos» (Insto mira, fase 4) for the floating panel: the local grammar, the marks, the confirmation and, optionally,
 * the «hacé que…» loop. Only the panel calls it, with the person's own words or taps. Runs on the main thread; the
 * tree work happens on the Accessibility service's thread and the network in [ScreenPlanner] on IO.
 */
class ScreenHandsController(
  private val settings: com.example.context.ScreenContextSettings,
  private val scope: CoroutineScope,
  private val planner: ScreenPlanner?,
  private val record: (ScreenActionMetrics.Kind, ScreenActionMetrics.Outcome) -> Unit,
) {
  private val state = MutableStateFlow(HandsUi())
  val ui: StateFlow<HandsUi> = state

  private var reading: ScreenActuator.Reading? = null
  private var selectedField: Mark? = null
  /** What waits for a number when a label matched several marks. */
  private var awaitingChoice: ((Mark) -> Unit)? = null
  private var confirmation: CompletableDeferred<Boolean>? = null
  private var planJob: Job? = null
  @Volatile private var interrupted = false

  private fun update(change: HandsUi.() -> HandsUi) { state.value = state.value.change() }

  /**
   * The person's words, from the panel. True when «manos» handled them (also to say why it could not act); false
   * when they are something else and must follow the panel's usual routing.
   */
  fun handle(text: String, screen: ScreenContext?): Boolean {
    val verb = ScreenVerbs.parse(text)
    val active = state.value.active
    if (verb == null) {
      if (!active) return false
      // With the marks on screen, free words are a «hacé que…» request.
      startPlan(text); return true
    }
    if (verb.needsSession && !active) return false
    if (!settings.handsEnabled()) {
      say("Para tocar y escribir en otras apps, activá «Permitir que Insto toque y escriba en otras apps» en Configuración → Insto mira.")
      return true
    }
    // Answers to a waiting step go through at once; everything else runs on its own, so the panel never blocks.
    when (verb) {
      ScreenVerb.Stop -> stop("Paré. No toco nada más.")
      ScreenVerb.Confirm -> if (confirmation?.complete(true) == null) say("No hay ningún paso esperando confirmación.")
      ScreenVerb.Cancel -> if (confirmation?.complete(false) == null) stop("Listo, no toco nada.")
      is ScreenVerb.Pick -> pick(verb.n)
      else -> scope.launch { dispatch(verb, screen) }
    }
    return true
  }

  private suspend fun dispatch(verb: ScreenVerb, screen: ScreenContext?) {
    when (verb) {
      ScreenVerb.Show -> show()
      ScreenVerb.Stop, ScreenVerb.Confirm, ScreenVerb.Cancel, is ScreenVerb.Pick -> Unit
      is ScreenVerb.Do -> startPlan(verb.goal)
      is ScreenVerb.Tap -> withMark(verb.ref, setOf(MarkType.TAP, MarkType.TOGGLE)) { mark ->
        propose(if (mark.type == MarkType.TOGGLE) ScreenActuator.Action.TOGGLE_ON.takeIf { !mark.checked } ?: ScreenActuator.Action.TOGGLE_OFF
          else ScreenActuator.Action.TAP, mark, null)
      }
      is ScreenVerb.Toggle -> withMark(verb.ref, setOf(MarkType.TOGGLE)) { mark ->
        propose(if (verb.on) ScreenActuator.Action.TOGGLE_ON else ScreenActuator.Action.TOGGLE_OFF, mark, null)
      }
      is ScreenVerb.Scroll -> {
        val action = if (verb.direction == ScreenVerb.Direction.DOWN) ScreenActuator.Action.SCROLL_FORWARD else ScreenActuator.Action.SCROLL_BACKWARD
        if (verb.ref != null) withMark(verb.ref, setOf(MarkType.SCROLL)) { propose(action, it, null) }
        else ensureReading { current ->
          val list = current.marks.filter { it.type == MarkType.SCROLL }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }
          if (list == null) say("No encontré nada para desplazar en esta pantalla.") else propose(action, list, null)
        }
      }
      ScreenVerb.Back -> ensureReading { propose(ScreenActuator.Action.BACK, null, null) }
      is ScreenVerb.Type -> {
        val value = verb.text ?: entityText(verb.entity, screen) ?: return
        val ref = verb.ref
        if (ref == null) {
          val field = selectedField
          if (field != null) propose(ScreenActuator.Action.TYPE, field, value)
          else ensureReading { current ->
            val fields = current.marks.filter { it.type == MarkType.TYPE }
            when (fields.size) {
              0 -> say("No veo ningún campo para escribir.")
              1 -> propose(ScreenActuator.Action.TYPE, fields.single(), value)
              else -> choose(fields, "¿En cuál escribo? Decí el número.") { propose(ScreenActuator.Action.TYPE, it, value) }
            }
          }
        } else withMark(ref, setOf(MarkType.TYPE)) { propose(ScreenActuator.Action.TYPE, it, value) }
      }
    }
  }

  /** «Señalar» or «mostrame qué puedo tocar». */
  fun show() {
    if (!settings.handsEnabled()) { say("Activá «Permitir que Insto toque y escriba en otras apps» en Configuración → Insto mira."); return }
    when (ScreenHands.availability()) {
      ScreenHands.Availability.READY -> Unit
      ScreenHands.Availability.NO_SERVICE -> { say("Para señalar, activá la Accesibilidad de Insto."); return }
      ScreenHands.Availability.OLD_ANDROID -> { say("Señalar necesita Android 11 o posterior."); return }
      ScreenHands.Availability.NEEDS_REACTIVATION -> { say("Para señalar, apagá y volvé a prender la Accesibilidad de Insto."); return }
    }
    interrupted = false
    scope.launch {
      update { copy(active = true, working = true, message = "Buscando qué se puede tocar…") }
      // The panel shrinks to its bar first, so it neither hides the elements nor gets marked.
      delay(COMPACT_SETTLE_MS)
      refresh()
    }
  }

  private suspend fun refresh(withImage: Boolean = false): ScreenActuator.Reading? {
    val result = read(withImage)
    if (result is ScreenActuator.ReadResult.Refused) {
      stop(refusal(result.reason)); return null
    }
    val current = (result as ScreenActuator.ReadResult.Ok).reading
    reading = current
    selectedField = null
    if (current.marks.isEmpty()) {
      update { copy(working = false, marks = 0, appLabel = current.appLabel, message = "No encontré nada para tocar en ${current.appLabel}.") }
      ScreenHands.clear()
      return current
    }
    ScreenHands.showMarks(current.marks, ::onOverlayTouch)
    update { copy(working = false, marks = current.marks.size, appLabel = current.appLabel, choices = emptyList(), pending = null,
      message = state.value.message.takeIf { planJob != null } ?: "Elegí un número: tocá la insignia o decí «el 3», «tocá Aceptar», «bajá»…") }
    return current
  }

  private suspend fun ensureReading(then: suspend (ScreenActuator.Reading) -> Unit) {
    val current = reading ?: run {
      if (ScreenHands.availability() != ScreenHands.Availability.READY) { show(); return }
      interrupted = false
      update { copy(active = true, working = true) }
      delay(COMPACT_SETTLE_MS)
      refresh() ?: return
    }
    then(current)
  }

  private suspend fun withMark(ref: ScreenVerb.Ref, types: Set<MarkType>, then: suspend (Mark) -> Unit) {
    if (ref is ScreenVerb.Ref.Number && reading == null) {
      // A number only means something once the person saw the badges.
      show(); say("Mirá los números en la pantalla y decime de nuevo cuál."); return
    }
    ensureReading { current ->
      when (ref) {
        is ScreenVerb.Ref.Number -> {
          val mark = current.marks.firstOrNull { it.n == ref.n }
          when {
            mark == null -> say("No hay un ${ref.n} en la pantalla.")
            mark.type !in types -> say("El ${ref.n} no se puede ${verbFor(types)}.")
            else -> then(mark)
          }
        }
        is ScreenVerb.Ref.Label -> when (val found = ScreenLabels.resolve(ref.text, current.marks, types)) {
          is ScreenLabels.Resolution.One -> then(found.mark)
          is ScreenLabels.Resolution.Many -> choose(found.marks, "Hay ${found.marks.size} que coinciden. Decí el número.", then)
          ScreenLabels.Resolution.None -> say("No encontré «${ref.text}» en la pantalla.")
        }
      }
    }
  }

  private fun choose(marks: List<Mark>, message: String, then: suspend (Mark) -> Unit) {
    val all = reading?.marks.orEmpty()
    awaitingChoice = { mark -> scope.launch { then(mark) } }
    ScreenHands.highlight(marks, all, null, ::onOverlayTouch)
    update { copy(choices = marks.map { it.n }, message = message) }
  }

  private fun pick(n: Int) {
    val current = reading ?: return say("Primero tocá «Señalar».")
    val mark = current.marks.firstOrNull { it.n == n } ?: return say("No hay un $n en la pantalla.")
    val waiting = awaitingChoice
    if (waiting != null) {
      if (n !in state.value.choices) return say("Elegí uno de los resaltados: ${state.value.choices.joinToString(", ")}.")
      awaitingChoice = null
      update { copy(choices = emptyList()) }
      waiting(mark); return
    }
    if (confirmation != null) return say("Primero confirmá o cancelá el paso.")
    if (planJob != null) return say("Estoy siguiendo tu pedido. Decí «pará» para hacerlo vos.")
    scope.launch {
      when (mark.type) {
        MarkType.TAP -> propose(ScreenActuator.Action.TAP, mark, null)
        MarkType.TOGGLE -> propose(if (mark.checked) ScreenActuator.Action.TOGGLE_OFF else ScreenActuator.Action.TOGGLE_ON, mark, null)
        MarkType.SCROLL -> propose(ScreenActuator.Action.SCROLL_FORWARD, mark, null)
        MarkType.TYPE -> {
          selectedField = mark
          ScreenHands.highlight(listOf(mark), current.marks, mark.label.ifBlank { "Campo ${mark.n}" }, ::onOverlayTouch)
          say("Decí «escribí …» y lo escribo en «${mark.label.ifBlank { "el ${mark.n}" }}».")
        }
      }
    }
  }

  /** Highlights the step and, unless it is low risk in «Seguir sin preguntar», waits for «Confirmar». */
  private suspend fun propose(action: ScreenActuator.Action, mark: Mark?, text: String?, reason: String? = null): ScreenActionMetrics.Outcome {
    val current = reading ?: return ScreenActionMetrics.Outcome.FAILED
    val risk = if (action == ScreenActuator.Action.TYPE) maxOf(Risk.MEDIUM, mark?.risk ?: Risk.MEDIUM) else mark?.risk ?: Risk.LOW
    val description = describe(action, mark, current.appLabel)
    mark?.let { ScreenHands.highlight(listOf(it), current.marks, it.label.ifBlank { "Elemento ${it.n}" }, ::onOverlayTouch) }
    val ask = risk != Risk.LOW || settings.handsMode() == HandsMode.CONFIRM_EACH
    if (ask) {
      val waiting = CompletableDeferred<Boolean>()
      confirmation = waiting
      update { copy(pending = HandsUi.Pending(description, text, reason, risk == Risk.HIGH), choices = emptyList(),
        message = if (risk == Risk.HIGH) "Esto puede no tener vuelta atrás. ¿Lo hago?" else "¿Lo hago?") }
      val accepted = try { waiting.await() } finally { confirmation = null }
      update { copy(pending = null) }
      if (!accepted) {
        record(kindOf(action), ScreenActionMetrics.Outcome.CANCELLED)
        if (planJob == null) { refresh(); say("No lo hice.") }
        return ScreenActionMetrics.Outcome.CANCELLED
      }
    } else {
      update { copy(message = description) }
      delay(LOW_RISK_PREVIEW_MS)
      if (interrupted) return ScreenActionMetrics.Outcome.CANCELLED
    }
    return execute(current, action, mark, text, description)
  }

  private suspend fun execute(current: ScreenActuator.Reading, action: ScreenActuator.Action, mark: Mark?, text: String?,
    description: String): ScreenActionMetrics.Outcome {
    update { copy(working = true, message = "Haciendo: $description") }
    val result = suspendCancellableCoroutine<ScreenActuator.Result> { continuation ->
      ScreenHands.perform(current, mark, action, text, settings.excludedPackages(), allowGesture = true) {
        if (continuation.isActive) continuation.resume(it)
      }
    }
    record(kindOf(action), result.outcome)
    val message = when (result.outcome) {
      ScreenActionMetrics.Outcome.DONE -> if (result.alreadyThere) "Ya estaba así. No toqué nada." else "Listo."
      ScreenActionMetrics.Outcome.UNCERTAIN -> "No pude confirmar que haya funcionado. No lo repito."
      ScreenActionMetrics.Outcome.CHANGED -> "La pantalla cambió. No toqué nada."
      ScreenActionMetrics.Outcome.FORBIDDEN -> "Ahí no puedo tocar ni escribir."
      else -> "No pude hacerlo."
    }
    if (result.outcome == ScreenActionMetrics.Outcome.DONE || result.outcome == ScreenActionMetrics.Outcome.UNCERTAIN) {
      if (!result.alreadyThere) update { copy(log = (log + "Insto hizo: ${past(action, mark)} en ${current.appLabel}").takeLast(5)) }
    }
    update { copy(working = false, message = message) }
    if (planJob == null && state.value.active) {
      delay(AFTER_ACTION_MS)
      if (state.value.active && confirmation == null) { refresh(); update { copy(message = message) } }
    }
    return result.outcome
  }

  // --- «hacé que…» ---

  private fun startPlan(goal: String) {
    if (planner == null) { say("«Hacé que…» no está disponible."); return }
    if (!settings.handsEnabled()) { say("Activá «Permitir que Insto toque y escriba en otras apps» en Configuración → Insto mira."); return }
    if (ScreenHands.availability() != ScreenHands.Availability.READY) { show(); return }
    if (!settings.imageConsent()) {
      say("Para «hacé que…» Insto manda a Gemini una imagen de la pantalla con los números. Aceptá primero el envío de imágenes en Insto mira.")
      return
    }
    planJob?.cancel()
    interrupted = false
    planJob = scope.launch {
      try { runPlan(goal.take(ScreenPlan.MAX_GOAL)) } catch (cancelled: CancellationException) { throw cancelled }
      catch (failure: ScreenPlanner.Failure) {
        record(ScreenActionMetrics.Kind.PLAN, ScreenActionMetrics.Outcome.FAILED)
        say(when (failure.kind) {
          ScreenPlanner.Kind.MISSING_KEY -> "Falta la clave de Gemini para «hacé que…»."
          ScreenPlanner.Kind.AUTH -> "Gemini rechazó la clave."
          ScreenPlanner.Kind.QUOTA -> "Se agotó la cuota de Gemini."
          ScreenPlanner.Kind.TIMEOUT -> "Gemini tardó demasiado. No toqué nada más."
          else -> "No pude consultar a Gemini. No toqué nada más."
        })
      } finally {
        planJob = null
        update { copy(planStep = 0, working = false) }
      }
    }
  }

  private suspend fun runPlan(goal: String) {
    update { copy(active = true, working = true, message = "Mirando la pantalla…") }
    delay(COMPACT_SETTLE_MS)
    val first = refresh() ?: return
    val startPackage = first.packageName
    var lastWindow = first.windowId
    val taken = mutableListOf<ScreenLoop.Taken>()
    val history = mutableListOf<ScreenPlan.Done>()
    while (true) {
      // The badges are on screen: the capture carries the same numbers the model must answer with.
      val shown = reading ?: return
      val result = read(withImage = true)
      if (result is ScreenActuator.ReadResult.Refused) { stop(refusal(result.reason)); return }
      val current = (result as ScreenActuator.ReadResult.Ok).reading
      val consistent = current.marks.size == shown.marks.size && current.marks.zip(shown.marks).all { (a, b) -> ScreenMarks.same(a, b) }
      if (!consistent) { reading = current; ScreenHands.showMarks(current.marks, ::onOverlayTouch) } else reading = current
      update { copy(planStep = taken.size + 1, working = true, marks = current.marks.size,
        message = "Paso ${taken.size + 1}: pensando con Gemini…") }
      val parsed = planner!!.next(goal, current.marks, history, current.appLabel, current.jpeg.takeIf { consistent })
      val decision = ScreenLoop.decide(parsed, taken, startPackage, current.packageName, current.windowId != lastWindow, interrupted)
      if (decision is ScreenLoop.Decision.End) {
        if (decision.stop == ScreenLoop.Stop.INVALID) record(ScreenActionMetrics.Kind.PLAN, ScreenActionMetrics.Outcome.INVALID)
        val high = (parsed as? ScreenPlan.Parsed.Step)?.mark?.takeIf { decision.stop == ScreenLoop.Stop.HIGH_RISK }
        if (high != null) {
          ScreenHands.highlight(listOf(high), current.marks, high.label.ifBlank { "Elemento ${high.n}" }, ::onOverlayTouch)
          say("El paso siguiente es «${high.label.ifBlank { "el ${high.n}" }}» y eso lo decidís vos. Si querés, decí «tocá el ${high.n}».")
        } else say(stopMessage(decision.stop, parsed))
        record(ScreenActionMetrics.Kind.PLAN, if (decision.stop == ScreenLoop.Stop.DONE) ScreenActionMetrics.Outcome.DONE else ScreenActionMetrics.Outcome.CANCELLED)
        return
      }
      val step = (decision as ScreenLoop.Decision.Go).step
      val (action, mark) = actionFor(step, current) ?: run { say("No encontré dónde desplazar. Paré."); return }
      val outcome = propose(action, mark, step.text, step.reason.ifBlank { null })
      taken += ScreenLoop.Taken(step.action, ScreenLoop.key(step.mark))
      history += ScreenPlan.Done(step.action, mark?.label, outcome.name.lowercase())
      if (outcome == ScreenActionMetrics.Outcome.CANCELLED) { say("Paré. No hice ese paso."); return }
      ScreenLoop.after(outcome)?.let { say(stopMessage(it, null)); return }
      if (interrupted) { say(stopMessage(ScreenLoop.Stop.USER, null)); return }
      lastWindow = current.windowId
      delay(AFTER_ACTION_MS)
      refresh() ?: return
    }
  }

  private fun actionFor(step: ScreenPlan.Parsed.Step, current: ScreenActuator.Reading): Pair<ScreenActuator.Action, Mark?>? = when (step.action) {
    ScreenPlan.Action.TAP -> ScreenActuator.Action.TAP to step.mark
    ScreenPlan.Action.TYPE -> ScreenActuator.Action.TYPE to step.mark
    ScreenPlan.Action.TOGGLE -> (if (step.mark?.checked == true) ScreenActuator.Action.TOGGLE_OFF else ScreenActuator.Action.TOGGLE_ON) to step.mark
    ScreenPlan.Action.BACK -> ScreenActuator.Action.BACK to null
    ScreenPlan.Action.SCROLL_DOWN, ScreenPlan.Action.SCROLL_UP -> {
      val target = step.mark ?: current.marks.filter { it.type == MarkType.SCROLL }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }
      target?.let { (if (step.action == ScreenPlan.Action.SCROLL_DOWN) ScreenActuator.Action.SCROLL_FORWARD else ScreenActuator.Action.SCROLL_BACKWARD) to it }
    }
    else -> null
  }

  // --- session ---

  /** A touch on the screen that is not a badge is the person's: it cancels a waiting step and stops a plan. */
  private fun onOverlayTouch(n: Int?) {
    if (n != null && confirmation == null) { pick(n); return }
    if (planJob != null) interrupted = true
    confirmation?.complete(false)
  }

  /** «Parar», closing or pausing the panel: no further step, the badges go away. */
  fun stop(message: String? = null) {
    interrupted = true
    confirmation?.complete(false)
    planJob?.cancel()
    planJob = null
    awaitingChoice = null
    reading = null
    selectedField = null
    ScreenHands.clear()
    update { copy(active = false, working = false, pending = null, choices = emptyList(), marks = 0, planStep = 0, message = message) }
  }

  fun confirm(accept: Boolean) { confirmation?.complete(accept) }

  /** The bar's buttons and the panel's «Señalar». */
  fun dismissMessage() = update { copy(message = null) }

  private fun say(message: String) = update { copy(message = message, working = false) }

  private suspend fun read(withImage: Boolean): ScreenActuator.ReadResult = suspendCancellableCoroutine { continuation ->
    ScreenHands.read(settings.excludedPackages(), withImage) { if (continuation.isActive) continuation.resume(it) }
  }

  private fun entityText(entity: ScreenVerb.Entity?, screen: ScreenContext?): String? {
    val kind = when (entity) {
      ScreenVerb.Entity.PHONE -> ScreenEntity.Kind.PHONE
      ScreenVerb.Entity.MAIL -> ScreenEntity.Kind.EMAIL
      ScreenVerb.Entity.URL -> ScreenEntity.Kind.URL
      ScreenVerb.Entity.DATE -> ScreenEntity.Kind.DATE
      ScreenVerb.Entity.ALIAS -> ScreenEntity.Kind.ALIAS
      ScreenVerb.Entity.CBU -> ScreenEntity.Kind.CBU
      null -> return null
    }
    val found = screen?.entities.orEmpty().filter { it.kind == kind }
    return when (found.size) {
      1 -> found.single().display
      0 -> { say("No veo ese dato en la pantalla."); null }
      else -> { say("Hay ${found.size} en la pantalla. Decime cuál, entre comillas."); null }
    }
  }

  private fun refusal(reason: ScreenForbidden.Reason): String = when (reason) {
    ScreenForbidden.Reason.NO_WINDOW -> "No encontré otra app en la pantalla."
    ScreenForbidden.Reason.OWN_APP -> "En Insto no toco nada."
    ScreenForbidden.Reason.EXCLUDED_APP -> "Esa app está en «Apps que Insto no mira»."
    ScreenForbidden.Reason.SYSTEM_APP -> "En permisos, instalaciones, Ajustes, Accesibilidad o compras de Google Play no toco nada."
    ScreenForbidden.Reason.LOCKED -> "Con el teléfono bloqueado no toco nada."
    ScreenForbidden.Reason.SECURE_WINDOW -> "Esa pantalla está protegida. No toco nada."
    ScreenForbidden.Reason.SECURE_UNKNOWN -> "No pude comprobar si la pantalla está protegida, así que no toco nada."
    ScreenForbidden.Reason.PASSWORD -> "En campos de contraseña no escribo."
    ScreenForbidden.Reason.DISABLED -> "La Accesibilidad de Insto no está conectada."
  }

  private fun stopMessage(stop: ScreenLoop.Stop, parsed: ScreenPlan.Parsed?): String = when (stop) {
    ScreenLoop.Stop.DONE -> "Listo, me parece que ya está. " + ((parsed as? ScreenPlan.Parsed.Finished)?.reason.orEmpty())
    ScreenLoop.Stop.UNSURE -> "No estoy seguro de cómo seguir. Seguí vos. " + ((parsed as? ScreenPlan.Parsed.Finished)?.reason.orEmpty())
    ScreenLoop.Stop.INVALID -> "La respuesta del modelo no fue válida. Paré sin tocar nada."
    ScreenLoop.Stop.MAX_STEPS -> "Hice ${ScreenLoop.MAX_STEPS} pasos, que es el máximo. Paré."
    ScreenLoop.Stop.USER -> "Paré porque tocaste la pantalla."
    ScreenLoop.Stop.APP_CHANGED -> "Cambió la app. Paré."
    ScreenLoop.Stop.WINDOW_CHANGED -> "Cambió la ventana sin que lo esperara. Paré."
    ScreenLoop.Stop.REPEATED -> "Iba a repetir el mismo paso. Paré."
    ScreenLoop.Stop.HIGH_RISK -> "El paso siguiente es de riesgo alto. Lo decidís vos."
    ScreenLoop.Stop.UNCERTAIN -> "No pude confirmar el último paso, así que paré."
    ScreenLoop.Stop.FAILED -> "No pude hacer el último paso. Paré."
  }.trim()

  private fun quoted(mark: Mark?) = mark?.label?.takeIf { it.isNotBlank() }?.let { "«$it»" } ?: mark?.let { "el ${it.n}" } ?: ""

  private fun describe(action: ScreenActuator.Action, mark: Mark?, app: String): String = when (action) {
    ScreenActuator.Action.TAP -> "Tocar ${quoted(mark)} en $app"
    ScreenActuator.Action.TYPE -> "Escribir en ${quoted(mark)} de $app"
    ScreenActuator.Action.SCROLL_FORWARD -> "Bajar en $app"
    ScreenActuator.Action.SCROLL_BACKWARD -> "Subir en $app"
    ScreenActuator.Action.TOGGLE_ON -> "Tildar ${quoted(mark)} en $app"
    ScreenActuator.Action.TOGGLE_OFF -> "Destildar ${quoted(mark)} en $app"
    ScreenActuator.Action.BACK -> "Volver atrás en $app"
  }

  private fun past(action: ScreenActuator.Action, mark: Mark?): String = when (action) {
    ScreenActuator.Action.TAP -> "tocó ${quoted(mark)}"
    ScreenActuator.Action.TYPE -> "escribió en ${quoted(mark)}"
    ScreenActuator.Action.SCROLL_FORWARD -> "bajó"
    ScreenActuator.Action.SCROLL_BACKWARD -> "subió"
    ScreenActuator.Action.TOGGLE_ON -> "tildó ${quoted(mark)}"
    ScreenActuator.Action.TOGGLE_OFF -> "destildó ${quoted(mark)}"
    ScreenActuator.Action.BACK -> "volvió atrás"
  }

  private fun verbFor(types: Set<MarkType>) = when {
    MarkType.TYPE in types -> "escribir"
    MarkType.SCROLL in types -> "desplazar"
    types == setOf(MarkType.TOGGLE) -> "tildar"
    else -> "tocar"
  }

  private fun kindOf(action: ScreenActuator.Action) = when (action) {
    ScreenActuator.Action.TAP -> ScreenActionMetrics.Kind.TAP
    ScreenActuator.Action.TYPE -> ScreenActionMetrics.Kind.TYPE
    ScreenActuator.Action.SCROLL_FORWARD, ScreenActuator.Action.SCROLL_BACKWARD -> ScreenActionMetrics.Kind.SCROLL
    ScreenActuator.Action.TOGGLE_ON, ScreenActuator.Action.TOGGLE_OFF -> ScreenActionMetrics.Kind.TOGGLE
    ScreenActuator.Action.BACK -> ScreenActionMetrics.Kind.BACK
  }

  companion object {
    /** The panel shrinks to its bar before the marks are read. */
    const val COMPACT_SETTLE_MS = 350L
    /** In «Seguir sin preguntar», how long a low-risk step stays highlighted before it runs. */
    const val LOW_RISK_PREVIEW_MS = 900L
    const val AFTER_ACTION_MS = 700L
  }
}
