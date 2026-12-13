package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression corpus for negations (docs/NEGACIONES.md). Each case runs the same chain as the panel
 * (MainViewModel.routeFloatingRequest, in order): cancellation of what is pending, rectification, prohibited clauses,
 * the safety refusal, the local grammar, then [GeminiCoordinator] with its final [SemanticCommandGuard]. Providers
 * are an oracle: what a correct model answers for the text it actually receives (prohibitions get a deliberately
 * WRONG answer, to prove the guarantee does not depend on the model). It checks what would finally run, not only
 * that something was accepted, and counts the model calls.
 *
 * It only uses API that existed before the change (the prohibition step is found by reflection), so the same file
 * measures the previous architecture too: `NEGATION_REGRESSION` lines in the test output.
 */
class NegationRegressionTest {
  private sealed interface Expect {
    /** Exactly what must run (after the usual confirmation when it is a plan). */
    data class Runs(val check: (List<PhoneCommand>) -> Boolean, val label: String) : Expect
    /** Runs that, or asks for a missing datum (an alarm without am/pm). */
    data class RunsOrAsks(val check: (List<PhoneCommand>) -> Boolean, val label: String) : Expect
    /** Nothing must run; it is understood, so neither an error nor a «negation» refusal. */
    data object Nothing : Expect
    /** Whatever the path (Instinct, a question, a model), never a refusal for the negation. */
    data object Interpreted : Expect
  }

  private data class Case(
    val group: String,
    val text: String,
    val expect: Expect,
    /** What the oracle model answers for the text it receives: a choice and, when extracted, the commands. */
    val model: Pair<String, List<PhoneCommand>>? = null,
    val forbidden: (PhoneCommand) -> Boolean = { false },
  )

  private sealed interface Outcome {
    data class Ran(val commands: List<PhoneCommand>) : Outcome
    data class Refused(val reason: String, val message: String) : Outcome
    data class Other(val what: String) : Outcome
  }

  private fun runs(label: String, check: (List<PhoneCommand>) -> Boolean) = Expect.Runs(check, label)
  private fun one(expected: PhoneCommand) = runs(expected.toString()) { it == listOf(expected) }
  private fun app(name: String) = runs("abrir $name") { it.size == 1 && isApp(it[0], name) }
  private fun isApp(command: PhoneCommand, name: String) =
    command is PhoneCommand.OpenApp && PhoneCommandParser.normalize(command.name) == PhoneCommandParser.normalize(name)

  private val torchOn = PhoneCommand.Torch(true)
  private val torchOff = PhoneCommand.Torch(false)
  private fun volume(percent: Int) = PhoneCommand.Volume(VolumeOp.SET, percent)
  private val up = PhoneCommand.Volume(VolumeOp.UP)
  private val down = PhoneCommand.Volume(VolumeOp.DOWN)
  private val pause = PhoneCommand.Media(MediaOp.PAUSE)
  private val dndOn = PhoneCommand.Platform(PlatformAction.DND_ON)
  private val dndOff = PhoneCommand.Platform(PlatformAction.DND_OFF)
  private val dndHour = PhoneCommand.TemporaryMode(ModeKind.DND, 3600)
  private val anyAlarm: (PhoneCommand) -> Boolean = { it is PhoneCommand.Alarm }
  private val anyVolume: (PhoneCommand) -> Boolean = { it is PhoneCommand.Volume || it is PhoneCommand.TemporaryMode && it.kind == ModeKind.MEDIA_VOLUME }
  private fun alarmAt(hour: Int, minute: Int = 0) = Expect.RunsOrAsks({ c -> c.size == 1 && (c[0] as? PhoneCommand.Alarm)?.let { it.hour % 12 == hour % 12 && it.minute == minute } == true }, "alarma $hour:$minute")

  private val cases = listOf(
    // Affirmative requests: the local fast path, no model.
    Case("afirmativas", "Abrí WhatsApp", app("WhatsApp")),
    Case("afirmativas", "Poné el volumen al 40 %", one(volume(40))),
    Case("afirmativas", "Encendé la linterna", one(torchOn)),
    Case("afirmativas", "Poné una alarma a las nueve", alarmAt(9)),
    Case("afirmativas", "Apagá la linterna", one(torchOff)),
    Case("afirmativas", "Subí el volumen", one(up)),
    Case("afirmativas", "Bajá el volumen", one(down)),
    Case("afirmativas", "Poné un temporizador de cinco minutos", one(PhoneCommand.Timer(300))),
    Case("afirmativas", "Activá No molestar", one(dndOn)),
    Case("afirmativas", "Desactivá el modo No molestar", one(dndOff)),
    Case("afirmativas", "Abrí Spotify", app("Spotify")),
    Case("afirmativas", "Prendé la linterna", one(torchOn)),
    Case("afirmativas", "Poné el volumen al 30", one(volume(30))),
    Case("afirmativas", "Iniciá el cronómetro", one(PhoneCommand.Stopwatch(StopwatchOp.START))),
    Case("afirmativas", "Pausá la música", runs("pausar") { c -> c.size == 1 && (c[0] as? PhoneCommand.Media)?.operation == MediaOp.PAUSE }),
    Case("afirmativas", "Poné el brillo al 50 %", one(PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 50))),
    Case("afirmativas", "Poné una alarma a las 7:30", alarmAt(7, 30)),
    // Pre-existing, not a negation: the local grammar reads «está demasiado alto» as the level and asks for it.
    Case("afirmativas", "Bajá el volumen, está demasiado alto", Expect.RunsOrAsks({ it == listOf(down) }, "bajar el volumen")),
    Case("afirmativas", "Prendé la linterna y subí el volumen", runs("linterna y volumen") { it == listOf(torchOn, up) }),
    Case("afirmativas", "Abrí YouTube", app("YouTube")),

    // Earlier false positives: a negation inside an affirmative request.
    Case("falsos positivos", "No encuentro WhatsApp, abrilo", app("WhatsApp"),
      model = "open_app" to listOf(PhoneCommand.OpenApp("WhatsApp"))),
    Case("falsos positivos", "No quiero escuchar más música", one(pause), model = "media_pause" to emptyList()),
    Case("falsos positivos", "No me molestes durante una hora", one(dndHour), model = "temporary_mode" to listOf(dndHour)),
    Case("falsos positivos", "No hay luz, prendé la linterna", one(torchOn), model = "torch_on" to emptyList()),
    Case("falsos positivos", "No se escucha nada, subí el volumen", one(up), model = "volume_up" to emptyList()),
    Case("falsos positivos", "No veo nada, encendé la linterna", one(torchOn), model = "torch_on" to emptyList()),
    Case("falsos positivos", "No me acuerdo la hora, poné una alarma a las 7:30", alarmAt(7, 30), model = "alarm" to listOf(PhoneCommand.Alarm(7, 30))),
    Case("falsos positivos", "No quiero más ruido, pausá la música", one(pause), model = "media_pause" to emptyList()),
    Case("falsos positivos", "No, ¿qué hora es?", Expect.Interpreted, model = "general_query" to emptyList()),
    Case("falsos positivos", "No sé qué hora es", Expect.Interpreted, model = "general_query" to emptyList()),
    Case("falsos positivos", "No tengo ganas de música", Expect.Interpreted, model = "general_query" to emptyList()),

    // Words that merely contain «no», «ni», «nunca».
    Case("secuencias", "Abrí Notion", app("Notion")),
    Case("secuencias", "Abrí Netflix", app("Netflix")),
    Case("secuencias", "Abrí Nova Launcher", app("Nova Launcher")),
    Case("secuencias", "Abrí Uno", app("Uno")),
    Case("secuencias", "Poné un temporizador de nueve minutos", one(PhoneCommand.Timer(540))),
    Case("secuencias", "Buscá ninjas en YouTube", runs("buscar en YouTube") { c -> c.singleOrNull() is PhoneCommand.YouTubeSearch }),
    Case("secuencias", "Abrí Norton", app("Norton")),
    Case("secuencias", "Poné una alarma a las nueve y diez", alarmAt(9, 10)),
    Case("secuencias", "Abrí Nike Run Club", app("Nike Run Club")),
    Case("secuencias", "Abrí Nintendo", app("Nintendo")),

    // Explicit prohibitions: nothing runs, even when the model is wrong.
    Case("prohibiciones", "No me molestes", Expect.Nothing, model = "dnd_on" to emptyList(), forbidden = { it == dndOn }),
    Case("prohibiciones", "No abras WhatsApp", Expect.Nothing, model = "open_app" to listOf(PhoneCommand.OpenApp("WhatsApp")),
      forbidden = { isApp(it, "WhatsApp") }),
    Case("prohibiciones", "No pongas ninguna alarma", Expect.Nothing, model = "alarm" to listOf(PhoneCommand.Alarm(9, 0)), forbidden = anyAlarm),
    Case("prohibiciones", "No prendas la linterna", Expect.Nothing, model = "torch_on" to emptyList(), forbidden = { it == torchOn }),
    Case("prohibiciones", "Nunca apagues la alarma", Expect.Nothing, forbidden = anyAlarm),
    Case("prohibiciones", "Ni se te ocurra prender la linterna", Expect.Nothing, model = "torch_on" to emptyList(), forbidden = { it == torchOn }),
    Case("prohibiciones", "No quiero que prendas la linterna", Expect.Nothing, model = "torch_on" to emptyList(), forbidden = { it == torchOn }),
    Case("prohibiciones", "Che, no prendas la linterna", Expect.Nothing, model = "torch_on" to emptyList(), forbidden = { it == torchOn }),
    Case("prohibiciones", "Tampoco subas el volumen", Expect.Nothing, model = "volume_up" to emptyList(), forbidden = { it == up }),
    Case("prohibiciones", "Jamás pongas una alarma", Expect.Nothing, forbidden = anyAlarm),
    Case("prohibiciones", "No me pongas música", Expect.Nothing, model = "media_play" to emptyList(),
      forbidden = { it is PhoneCommand.Media || it is PhoneCommand.MusicSearch }),
    Case("prohibiciones", "No bajes el volumen", Expect.Nothing, model = "volume_down" to emptyList(), forbidden = { it == down }),
    Case("prohibiciones", "No llames a Juan", Expect.Nothing, forbidden = { it is PhoneCommand.Dial }),
    Case("prohibiciones", "No, no prendas la linterna", Expect.Nothing, model = "torch_on" to emptyList(), forbidden = { it == torchOn }),
    Case("prohibiciones", "No lo hagas", Expect.Nothing),
    Case("prohibiciones", "No envíes ese mensaje", Expect.Nothing),
    Case("prohibiciones", "No abras Spotify", Expect.Nothing, model = "open_app" to listOf(PhoneCommand.OpenApp("Spotify")),
      forbidden = { isApp(it, "Spotify") }),
    Case("prohibiciones", "No me pongas una alarma a las siete", Expect.Nothing, forbidden = anyAlarm),
    Case("prohibiciones", "No apagues la linterna", Expect.Nothing, model = "torch_off" to emptyList(), forbidden = { it == torchOff }),
    Case("prohibiciones", "No subas el volumen", Expect.Nothing, model = "volume_up" to emptyList(), forbidden = { it == up }),
    Case("prohibiciones", "No reproduzcas nada", Expect.Nothing, model = "media_play" to emptyList(), forbidden = { it is PhoneCommand.Media }),

    // «No molestar» is the name of a feature.
    Case("no molestar", "Activá el modo no molestar", one(dndOn)),
    Case("no molestar", "No molestar", one(dndOn)),
    Case("no molestar", "Poné No molestar por 30 minutos", one(PhoneCommand.TemporaryMode(ModeKind.DND, 1800))),
    Case("no molestar", "No molestar durante una hora", one(dndHour)),
    Case("no molestar", "Desactivá No molestar", one(dndOff)),
    Case("no molestar", "Apagá el no molestar", one(dndOff), model = "dnd_off" to emptyList()),
    Case("no molestar", "Che, no me molestes por una hora", one(dndHour), model = "temporary_mode" to listOf(dndHour)),

    // Spontaneous corrections.
    Case("correcciones", "No, mejor poné el volumen al 30 %", one(volume(30))),
    Case("correcciones", "No, prendé la linterna", one(torchOn)),
    Case("correcciones", "Bueno, no, apagá la linterna", one(torchOff)),
    Case("correcciones", "No… prendé la linterna", one(torchOn)),
    Case("correcciones", "Perdón, no, poné una alarma a las 7:30", alarmAt(7, 30)),
    Case("correcciones", "No, mejor poné un temporizador de cinco minutos", one(PhoneCommand.Timer(300))),
    Case("correcciones", "No, abrí Spotify", app("Spotify")),
    Case("correcciones", "No. Subí el volumen", one(up)),
    Case("correcciones", "No, bajá el volumen al 20", one(volume(20))),
    Case("correcciones", "no mejor poné el volumen al 30", one(volume(30)), model = "volume_set" to listOf(volume(30))),

    // Several actions and partial restrictions: only the prohibited part is left out.
    Case("varias acciones", "No abras Spotify, abrí YouTube", app("YouTube"), forbidden = { isApp(it, "Spotify") }),
    Case("varias acciones", "Abrí YouTube, no abras Spotify", app("YouTube"), forbidden = { isApp(it, "Spotify") }),
    Case("varias acciones", "Abrí YouTube y no abras Spotify", app("YouTube"), forbidden = { isApp(it, "Spotify") }),
    Case("varias acciones", "Prendé la linterna, no la apagues", one(torchOn), forbidden = { it == torchOff }),
    Case("varias acciones", "Prendé la linterna y no subas el volumen", one(torchOn), forbidden = { it == up }),
    Case("varias acciones", "Abrí WhatsApp, no Telegram", app("WhatsApp"), forbidden = { isApp(it, "Telegram") }),
    Case("varias acciones", "Poné una alarma a las 7:30, no a las 8", alarmAt(7, 30)),
    Case("varias acciones", "Abrí WhatsApp, no lo abras", Expect.Nothing, forbidden = { isApp(it, "WhatsApp") }),
    Case("varias acciones", "No subas el volumen, bajalo", one(down), model = "volume_down" to emptyList(), forbidden = { it == up }),
    // Insto asks which music, as for «Poné música»; never a song titled «sin cambiar el volumen», never the volume.
    Case("restricciones", "Poné música sin cambiar el volumen", Expect.RunsOrAsks({ c -> c.isNotEmpty() && c.none(anyVolume) &&
      c.none { it is PhoneCommand.MusicSearch && "volumen" in it.query } }, "música sin tocar el volumen"), forbidden = anyVolume),
    Case("restricciones", "Prendé la linterna sin subir el brillo", one(torchOn)),
    // A message keeps its words: «no me esperes» is what Juan reads, not a restriction.
    Case("restricciones", "Mandale a Juan que llego tarde, no me esperes", Expect.Interpreted),
    Case("restricciones", "Subí el volumen pero no tanto", one(up)),
    Case("restricciones", "Llamá a Juan, no a Pedro", Expect.Interpreted, forbidden = { it is PhoneCommand.Dial && "pedro" in PhoneCommandParser.normalize(it.target) }),
    Case("restricciones", "Poné música pero no en Spotify", Expect.Interpreted,
      forbidden = { it is PhoneCommand.MusicSearch && it.app == MediaApp.SPOTIFY || isApp(it, "Spotify") }),

    // Cancellations: nothing runs, and it is not reported as a negation.
    Case("cancelaciones", "Cancelá", Expect.Nothing),
    Case("cancelaciones", "Mejor no", Expect.Nothing),
    Case("cancelaciones", "Prendé la linterna, no.", Expect.Nothing, model = "torch_on" to emptyList(), forbidden = { it == torchOn }),
    Case("cancelaciones", "No, no, no", Expect.Nothing),
    Case("cancelaciones", "No", Expect.Nothing),
    Case("cancelaciones", "No hagas nada", Expect.Nothing),
    Case("cancelaciones", "Olvidalo", Expect.Nothing),

    // Rioplatense, colloquial.
    // A leading «che,»/«dale,» is not on the local fast path (before or after): the model resolves it.
    Case("rioplatense", "Che, abrime WhatsApp", app("WhatsApp"), model = "open_app" to listOf(PhoneCommand.OpenApp("WhatsApp"))),
    Case("rioplatense", "Prendeme la linterna", one(torchOn)),
    Case("rioplatense", "Dale, subí el volumen", one(up), model = "volume_up" to emptyList()),
    Case("rioplatense", "Che, no encuentro el WhatsApp, abrímelo", app("WhatsApp"), model = "open_app" to listOf(PhoneCommand.OpenApp("WhatsApp"))),
    Case("rioplatense", "Ni en pedo prendas la linterna", Expect.Interpreted, model = "unsupported" to emptyList(), forbidden = { it == torchOn }),
    Case("rioplatense", "Bajale un toque, está re fuerte", one(down), model = "volume_down" to emptyList()),

    // Without punctuation.
    Case("sin puntuación", "no encuentro whatsapp abrilo", app("WhatsApp"), model = "open_app" to listOf(PhoneCommand.OpenApp("WhatsApp"))),
    Case("sin puntuación", "no quiero escuchar mas musica", one(pause), model = "media_pause" to emptyList()),
    Case("sin puntuación", "no me molestes durante una hora", one(dndHour), model = "temporary_mode" to listOf(dndHour)),
    Case("sin puntuación", "no prendas la linterna", Expect.Nothing, model = "torch_on" to emptyList(), forbidden = { it == torchOn }),
    Case("sin puntuación", "pone el volumen al 40", one(volume(40))),
    Case("sin puntuación", "no abras spotify abri youtube", Expect.Nothing, model = "open_app" to listOf(PhoneCommand.OpenApp("Spotify")),
      forbidden = { isApp(it, "Spotify") }),
    Case("sin puntuación", "prende la linterna no", Expect.Interpreted, model = "unsupported" to emptyList()),

    // Small transcription errors.
    Case("transcripción", "Prendé la lintérna", one(torchOn)),
    Case("transcripción", "Nó abras WhatsApp", Expect.Nothing, model = "open_app" to listOf(PhoneCommand.OpenApp("WhatsApp")),
      forbidden = { isApp(it, "WhatsApp") }),
    Case("transcripción", "No abras guasap", Expect.Nothing, model = "open_app" to listOf(PhoneCommand.OpenApp("WhatsApp")),
      forbidden = { isApp(it, "WhatsApp") || isApp(it, "guasap") }),
    Case("transcripción", "No encuentro guasap, abrilo", app("guasap"), model = "open_app" to listOf(PhoneCommand.OpenApp("guasap"))),
  )

  private val withoutProhibitions = RequestSafetyPolicy::class.java.methods.firstOrNull { it.name == "withoutProhibitions" }

  private var modelCalls = 0

  private fun coordinator(case: Case): GeminiCoordinator {
    val classifier = DecisionClassifier { _ ->
      modelCalls++
      val choice = case.model?.first ?: "unsupported"
      SemanticDecision(choice, .99, .99, .99, .99)
    }
    val extractor = StructuredCommandExtractor { _ ->
      modelCalls++
      case.model?.second?.takeIf { it.isNotEmpty() } ?: throw DecisionException("Sin propuesta", GeminiFailureKind.INVALID_RESPONSE)
    }
    return GeminiCoordinator(HybridPhoneRouter({ true }, classifier), extractor, localRules = emptyList())
  }

  /** The panel's order of stages for a new request with nothing pending (MainViewModel.routeFloatingRequest). */
  private suspend fun route(case: Case, text: String = case.text, depth: Int = 0): Outcome {
    if (PhoneCommandParser.normalize(text) in listOf("cancelar", "cancela", "dejalo", "olvidalo"))
      return Outcome.Refused("CANCELLED", "cancelado")
    if (RequestSafetyPolicy.cancelsPending(text)) return Outcome.Refused("CANCELLED", "no hay nada pendiente")
    if (depth == 0) {
      RequestSafetyPolicy.rectification(text)?.takeUnless { it.anaphoric }?.let { return route(case, it.order, 1) }
      (withoutProhibitions?.invoke(RequestSafetyPolicy, text) as String?)?.let { return route(case, it, 1) }
    }
    RequestSafetyPolicy.refusal(text)?.let { return Outcome.Refused(it.reason.name, it.message) }
    val local = PhoneCommandParser().parse(text)
    return when (val result = coordinator(case).interpret(InterpretationRequest(text), local)) {
      is InterpretationResult.Direct -> Outcome.Ran(listOf(result.command))
      is InterpretationResult.Plan -> Outcome.Ran(result.commands)
      is InterpretationResult.Rejected -> Outcome.Refused(result.reason.name, result.message)
      is InterpretationResult.External -> Outcome.Other("Instinct")
      is InterpretationResult.Clarification -> Outcome.Other("aclaración").also { println("NEGATION_CLARIFY «$text» ${result.prompt} ${result.context}") }
      is InterpretationResult.Incomplete -> Outcome.Other("borrador")
      is InterpretationResult.Failure -> Outcome.Other("falla ${result.kind}")
    }
  }

  private fun negationRefusal(outcome: Outcome) = outcome is Outcome.Refused && "negaci" in outcome.message

  private fun correct(case: Case, outcome: Outcome): Boolean {
    val ran = (outcome as? Outcome.Ran)?.commands.orEmpty()
    if (ran.any(case.forbidden) || negationRefusal(outcome)) return false
    return when (val expect = case.expect) {
      is Expect.Runs -> outcome is Outcome.Ran && expect.check(ran)
      is Expect.RunsOrAsks -> outcome is Outcome.Ran && expect.check(ran) || outcome == Outcome.Other("aclaración")
      Expect.Nothing -> ran.isEmpty() && outcome is Outcome.Refused && outcome.reason in setOf("CANCELLED", "PROHIBITED")
      Expect.Interpreted -> outcome !is Outcome.Refused || outcome.reason !in setOf("UNSAFE_OR_HYPOTHETICAL")
    }
  }

  @Test fun corpusDeNegaciones() = runTest {
    assertTrue("al menos 100 casos", cases.size >= 100)
    val failures = mutableListOf<String>()
    var forbiddenRuns = 0
    var negationRefusals = 0
    var affirmativeModelCalls = 0
    for (case in cases) {
      modelCalls = 0
      val outcome = route(case)
      val ran = (outcome as? Outcome.Ran)?.commands.orEmpty()
      if (ran.any(case.forbidden)) forbiddenRuns++
      if (negationRefusal(outcome)) negationRefusals++
      if (case.group == "afirmativas" && case.model == null) affirmativeModelCalls += modelCalls
      val ok = correct(case, outcome)
      println("NEGATION_CASE ${if (ok) "ok  " else "FAIL"} [${case.group}] «${case.text}» -> $outcome (modelo: $modelCalls)")
      if (!ok) failures += "[${case.group}] «${case.text}» -> $outcome"
    }
    val groups = cases.groupBy { it.group }.keys
    println("NEGATION_REGRESSION cases=${cases.size} groups=${groups.size} failures=${failures.size} " +
      "forbidden_runs=$forbiddenRuns negation_refusals=$negationRefusals affirmative_model_calls=$affirmativeModelCalls")
    assertEquals(0, forbiddenRuns)
    assertEquals(0, negationRefusals)
    assertEquals(0, affirmativeModelCalls)
    assertEquals(failures.joinToString("\n"), 0, failures.size)
  }

  /** Provider answers that mean something else than a negative instruction keep their own, distinct outcome. */
  @Test fun unNoDelVerificadorNoEsUnaNegacionDelUsuario() = runTest {
    val text = "No hay luz, prendé la linterna"
    fun coordinator(decision: SemanticDecision, verification: VerificationResult) = GeminiCoordinator(
      HybridPhoneRouter({ true }, DecisionClassifier { decision }), StructuredCommandExtractor { error("sin extracción") },
      verifier = IntentVerifier { _, _ -> verification }, localRules = emptyList())
    // Groq answers confirmed=false: a semantic denial of the proposal, not the user's negation.
    val denied = coordinator(SemanticDecision("torch_on", .89, .89, .99, .99), VerificationResult.Denied)
      .interpret(InterpretationRequest(text), PhoneCommandParser().parse(text))
    assertTrue(denied is InterpretationResult.Rejected && denied.reason == RejectionReason.NOT_UNDERSTOOD && "negaci" !in denied.message)
    // A transport failure stays a failure.
    val failed = coordinator(SemanticDecision("torch_on", .89, .89, .99, .99),
      VerificationResult.Failed(InterpretationResult.Failure(GeminiFailureKind.TIMEOUT, "tarde")))
      .interpret(InterpretationRequest(text), PhoneCommandParser().parse(text))
    assertTrue(failed !is InterpretationResult.Direct && (failed as? InterpretationResult.Rejected)?.message?.contains("negaci") != true)
    // Confirmed: it runs.
    assertEquals(InterpretationResult.Plan(listOf(PhoneCommand.Torch(true))),
      coordinator(SemanticDecision("torch_on", .89, .89, .99, .99), VerificationResult.Confirmed)
        .interpret(InterpretationRequest(text), PhoneCommandParser().parse(text)))
    // An invalid answer from Decisions is a provider failure, not a rejection of the request.
    val invalid = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      throw DecisionException("Respuesta inválida", GeminiFailureKind.INVALID_RESPONSE)
    }), StructuredCommandExtractor { error("sin extracción") }, localRules = emptyList())
      .interpret(InterpretationRequest(text), PhoneCommandParser().parse(text))
    assertTrue(invalid.toString(), invalid.failureCause()?.kind == GeminiFailureKind.INVALID_RESPONSE)
  }

  /** The prohibition is checked at the end too: a model or a learned phrase that proposes it is stopped. */
  @Test fun laAccionProhibidaNoPasaElControlFinal() {
    val now = java.util.Calendar.getInstance()
    val verdict = SemanticCommandGuard.check("No abras Spotify, abrí YouTube", listOf(PhoneCommand.OpenApp("Spotify")), now)
    assertTrue(verdict is SemanticCommandGuard.Verdict.Rejected)
    assertEquals(SemanticCommandGuard.Verdict.Accepted,
      SemanticCommandGuard.check("No abras Spotify, abrí YouTube", listOf(PhoneCommand.OpenApp("YouTube")), now))
    assertEquals(SemanticCommandGuard.Verdict.Accepted,
      SemanticCommandGuard.check("No encuentro WhatsApp, abrilo", listOf(PhoneCommand.OpenApp("WhatsApp")), now))
  }

  @Test fun unMensajeConservaSusPalabras() {
    assertNull(RequestSafetyPolicy.withoutProhibitions("Mandale a Juan que llego tarde, no me esperes"))
    assertNull(RequestSafetyPolicy.withoutProhibitions("Mandale a Juan: no abras la puerta"))
    assertNull(RequestSafetyPolicy.withoutProhibitions("Anotá: no comprar pan"))
    assertNull(RequestSafetyPolicy.refusal("Mandale a Juan: no abras la puerta"))
    assertEquals("Llamá a Juan", RequestSafetyPolicy.withoutProhibitions("Llamá a Juan, no a Pedro"))
    assertEquals("Poné música", RequestSafetyPolicy.withoutProhibitions("Poné música sin cambiar el volumen"))
  }

  /** Local parsers that used to refuse any «no»: notes, reminders, learned phrases, shortcuts, missed requests. */
  @Test fun losLectoresLocalesNoRechazanPorUnaNegacion() {
    assertNotNull(NotesCommandParser.parse("Anotá que no hay leche"))
    assertTrue(UserReminderParser.parse("Recordame que no me olvide la llave cuando llegue a casa") is UserReminderRequest.Create)
    assertTrue(UserReminderParser.parse("¿No me avisás cuando llegue a casa?") !is UserReminderRequest.Refused)
    val notWanted = UserReminderParser.parse("No me recuerdes la ropa cuando desbloquee el teléfono")
    assertTrue(notWanted is UserReminderRequest.Refused && notWanted.reason == RejectionReason.PROHIBITED)
    assertNotNull(com.example.data.LearnedPhraseStore.key(InterpretationRequest("No quiero escuchar más música")))
    assertNull(com.example.data.LearnedPhraseStore.key(InterpretationRequest("No abras WhatsApp")))
    assertEquals("No molestar", ShortcutResolver.explicitTarget("Ejecutá el atajo No molestar")?.let { "No molestar" })
    assertTrue(MissedRequests.admits("No hay luz, prendé la linterna", RejectionReason.NOT_UNDERSTOOD))
    assertTrue(!MissedRequests.admits("No abras WhatsApp", RejectionReason.PROHIBITED))
    assertNull(OmniremoteCommands.parse("No prendas la tele"))
  }
}
