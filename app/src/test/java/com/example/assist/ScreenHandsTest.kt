package com.example.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Insto mira, fase 4 («manos»): marks, labels, risk, forbidden windows, grammar, planner schema and loop. Pure. */
class ScreenHandsTest {
  private fun box(l: Int, t: Int, r: Int, b: Int) = UiNode.Box(l, t, r, b)
  private fun button(label: String, l: Int, t: Int, r: Int = l + 200, b: Int = t + 80, id: String? = null) =
    UiNode(id = id, text = label, className = "android.widget.Button", clickable = true, bounds = box(l, t, r, b))

  // --- marks: numbering and filtering ---

  @Test fun marksAreNumberedInReadingOrder() {
    val nodes = listOf(
      button("Abajo", 0, 900),
      button("Derecha", 600, 105),
      button("Izquierda", 0, 100),
      UiNode(text = "Buscar", className = "android.widget.EditText", editable = true, bounds = box(0, 300, 1000, 400)),
    )
    val marks = ScreenMarks.actionables(nodes)
    assertEquals(listOf("Izquierda", "Derecha", "Buscar", "Abajo"), marks.map { it.label })
    assertEquals(listOf(1, 2, 3, 4), marks.map { it.n })
    assertEquals(MarkType.TYPE, marks[2].type)
  }

  @Test fun hiddenDisabledTinyAndPasswordNodesAreNotMarked() {
    val nodes = listOf(
      button("Visible", 0, 0),
      button("Oculto", 0, 100).copy(visible = false),
      button("Apagado", 0, 200).copy(enabled = false),
      button("Chiquito", 0, 300, 4, 304),
      UiNode(text = "", className = "android.widget.EditText", editable = true, password = true, bounds = box(0, 400, 900, 480)),
      UiNode(hint = "Contraseña", className = "android.widget.EditText", editable = true, bounds = box(0, 500, 900, 580)),
      UiNode(text = "Solo texto", bounds = box(0, 600, 900, 680)),
    )
    assertEquals(listOf("Visible"), ScreenMarks.actionables(nodes).map { it.label })
  }

  @Test fun duplicatesAndContainersAreDropped() {
    val row = UiNode(className = "android.widget.LinearLayout", clickable = true, bounds = box(0, 0, 1000, 200))
    val inner = button("Más", 800, 50, 950, 150)
    val repeat = inner.copy(description = "otra vista igual")
    val list = UiNode(className = "androidx.recyclerview.widget.RecyclerView", scrollable = true, bounds = box(0, 0, 1000, 2000))
    val marks = ScreenMarks.actionables(listOf(list, row, inner, repeat))
    assertEquals(listOf(MarkType.SCROLL, MarkType.TAP), marks.map { it.type })
    assertEquals("Más", marks[1].label)
  }

  @Test fun aContainerWithoutOwnLabelTakesTheTextInside() {
    val row = UiNode(className = "android.widget.LinearLayout", clickable = true, bounds = box(0, 0, 1000, 200))
    val text = UiNode(text = "Wi‑Fi", bounds = box(40, 40, 400, 120))
    assertEquals("Wi‑Fi", ScreenMarks.actionables(listOf(row, text)).single().label)
  }

  @Test fun atMostThirtyMarksAndNoneUnderInstosPanel() {
    val nodes = (0 until 40).map { button("B$it", 0, it * 100) }
    assertEquals(ScreenMarks.MAX_MARKS, ScreenMarks.actionables(nodes).size)
    val underPanel = ScreenMarks.actionables(nodes, obstructions = listOf(box(0, 2000, 1080, 5000)))
    assertTrue(underPanel.none { it.bounds.centerY >= 2000 })
  }

  @Test fun aMarkIsResolvedAgainOnlyIfItStillIsTheSame() {
    val confirmed = ScreenMarks.actionables(listOf(button("Aceptar", 100, 100, id = "app:id/ok"))).single()
    val moved = ScreenMarks.actionables(listOf(button("Aceptar", 110, 115, id = "app:id/ok"))).single()
    assertEquals(moved, ScreenMarks.resolve(confirmed, listOf(moved)))
    val far = ScreenMarks.actionables(listOf(button("Aceptar", 400, 600, id = "app:id/ok")))
    assertNull(ScreenMarks.resolve(confirmed, far))
    val renamed = ScreenMarks.actionables(listOf(button("Cancelar", 100, 100, id = "app:id/ok")))
    assertNull(ScreenMarks.resolve(confirmed, renamed))
  }

  // --- labels ---

  @Test fun labelsResolveExactlyThenByStemAndReportAmbiguity() {
    val marks = ScreenMarks.actionables(listOf(
      button("Aceptar", 0, 0), button("Aceptar todo", 0, 100), button("Cancelar", 0, 200),
      UiNode(hint = "Buscar", className = "android.widget.EditText", editable = true, bounds = box(0, 300, 900, 380)),
    ))
    assertEquals("Aceptar", (ScreenLabels.resolve("aceptar", marks) as ScreenLabels.Resolution.One).mark.label)
    assertEquals("Buscar", (ScreenLabels.resolve("búsqueda", marks, setOf(MarkType.TYPE)) as ScreenLabels.Resolution.One).mark.label)
    assertEquals(ScreenLabels.Resolution.None, ScreenLabels.resolve("enviar", marks))
    val many = ScreenMarks.actionables(listOf(button("Comprar", 0, 0), button("Comprar", 0, 300)))
    assertEquals(2, (ScreenLabels.resolve("comprar", many) as ScreenLabels.Resolution.Many).marks.size)
  }

  // --- risk ---

  @Test fun riskyLabelsAreHigh() {
    for (label in listOf("Enviar", "Pagar ahora", "Transferir", "Comprar", "Confirmar", "Eliminar", "Borrar", "Aceptar",
      "Permitir", "Instalar", "Publicar", "Cerrar sesión", "Send", "Buy now")) {
      assertEquals(label, Risk.HIGH, ScreenRisk.classify(label, null, MarkType.TAP))
    }
    assertEquals(Risk.HIGH, ScreenRisk.classify("", "com.app:id/sendButton", MarkType.TAP))
    assertEquals(Risk.LOW, ScreenRisk.classify("Página siguiente", null, MarkType.TAP))
    assertEquals(Risk.LOW, ScreenRisk.classify("Filtros", null, MarkType.TAP))
    assertEquals(Risk.MEDIUM, ScreenRisk.classify("Buscar", null, MarkType.TYPE))
  }

  // --- forbidden ---

  @Test fun forbiddenWindowsAreRefused() {
    val own = "com.example"
    assertEquals(ScreenForbidden.Reason.OWN_APP, ScreenForbidden.window(own, own, emptySet(), false, false))
    assertEquals(ScreenForbidden.Reason.LOCKED, ScreenForbidden.window("com.app", own, emptySet(), true, false))
    assertEquals(ScreenForbidden.Reason.EXCLUDED_APP, ScreenForbidden.window("com.bank", own, setOf("com.bank"), false, false))
    assertEquals(ScreenForbidden.Reason.SECURE_WINDOW, ScreenForbidden.window("com.app", own, emptySet(), false, true))
    assertEquals(ScreenForbidden.Reason.SECURE_UNKNOWN, ScreenForbidden.window("com.app", own, emptySet(), false, null))
    assertEquals(ScreenForbidden.Reason.NO_WINDOW, ScreenForbidden.window(null, own, emptySet(), false, false))
    for (pkg in listOf("com.google.android.permissioncontroller", "com.android.permissioncontroller",
      "com.google.android.packageinstaller", "com.android.packageinstaller", "com.android.settings", "com.android.vending",
      "com.oem.permissioncontroller")) {
      assertEquals(pkg, ScreenForbidden.Reason.SYSTEM_APP, ScreenForbidden.window(pkg, own, emptySet(), false, false))
    }
    assertNull(ScreenForbidden.window("com.android.chrome", own, emptySet(), false, false))
    assertEquals(ScreenForbidden.Reason.PASSWORD, ScreenForbidden.node(UiNode(editable = true, password = true)))
  }

  // --- grammar ---

  @Test fun localVerbsParse() {
    assertEquals(ScreenVerb.Tap(ScreenVerb.Ref.Number(3)), ScreenVerbs.parse("Tocá el 3"))
    assertEquals(ScreenVerb.Tap(ScreenVerb.Ref.Number(3)), ScreenVerbs.parse("tocá el tres"))
    assertEquals(ScreenVerb.Tap(ScreenVerb.Ref.Label("aceptar")), ScreenVerbs.parse("Tocá Aceptar"))
    assertEquals(ScreenVerb.Tap(ScreenVerb.Ref.Label("enviar")), ScreenVerbs.parse("apretá Enviar"))
    assertEquals(ScreenVerb.Show, ScreenVerbs.parse("Mostrame qué puedo tocar"))
    assertEquals(ScreenVerb.Pick(3), ScreenVerbs.parse("el 3"))
    assertEquals(ScreenVerb.Scroll(ScreenVerb.Direction.DOWN, null), ScreenVerbs.parse("bajá"))
    assertEquals(ScreenVerb.Scroll(ScreenVerb.Direction.UP, null), ScreenVerbs.parse("subí un poco"))
    assertEquals(ScreenVerb.Scroll(ScreenVerb.Direction.DOWN, ScreenVerb.Ref.Number(2)), ScreenVerbs.parse("bajá en el 2"))
    assertEquals(ScreenVerb.Back, ScreenVerbs.parse("volvé"))
    assertEquals(ScreenVerb.Toggle(true, ScreenVerb.Ref.Number(4)), ScreenVerbs.parse("tildá el 4"))
    assertEquals(ScreenVerb.Toggle(false, ScreenVerb.Ref.Number(4)), ScreenVerbs.parse("destildá el 4"))
    assertEquals(ScreenVerb.Stop, ScreenVerbs.parse("pará"))
    assertEquals(ScreenVerb.Do("poné el filtro más barato"), ScreenVerbs.parse("Hacé que poné el filtro más barato"))
    // Ordinary orders are not screen verbs.
    assertNull(ScreenVerbs.parse("bajá el volumen"))
    assertNull(ScreenVerbs.parse("poné un timer de 5 minutos"))
    assertNull(ScreenVerbs.parse("prendé la linterna"))
  }

  @Test fun typedTextComesOnlyFromThePersonsWords() {
    assertEquals(ScreenVerb.Type("Hola, Ana", null, ScreenVerb.Ref.Number(2)), ScreenVerbs.parse("escribí \"Hola, Ana\" en el 2"))
    assertEquals(ScreenVerb.Type("pizza", null, ScreenVerb.Ref.Label("busqueda")), ScreenVerbs.parse("Escribí «pizza» en el campo de búsqueda"))
    assertEquals(ScreenVerb.Type("pizza napolitana", null, ScreenVerb.Ref.Label("busqueda")),
      ScreenVerbs.parse("escribí pizza napolitana en el campo de búsqueda"))
    assertEquals(ScreenVerb.Type("Juan Pérez", null, ScreenVerb.Ref.Number(5)), ScreenVerbs.parse("escribí Juan Pérez en el 5"))
    assertEquals(ScreenVerb.Type("hola", null, null), ScreenVerbs.parse("escribí hola"))
    assertEquals(ScreenVerb.Type(null, ScreenVerb.Entity.PHONE, null), ScreenVerbs.parse("escribí ese número"))
    assertEquals(ScreenVerb.Type(null, ScreenVerb.Entity.PHONE, ScreenVerb.Ref.Number(1)), ScreenVerbs.parse("escribí ese número en el 1"))
    // Text is exact: case and accents are kept.
    assertEquals("Ñandú SA", (ScreenVerbs.parse("escribí 'Ñandú SA' en el 3") as ScreenVerb.Type).text)
    // A bare «escribí» needs a session: «escribí a mamá que…» keeps going to messages when no marks are shown.
    assertTrue(ScreenVerbs.parse("escribí a mamá que llego tarde")!!.needsSession)
    assertFalse(ScreenVerbs.parse("escribí \"hola\" en el 2")!!.needsSession)
  }

  // --- planner schema ---

  private val planMarks = ScreenMarks.actionables(listOf(
    button("Filtros", 0, 0),
    UiNode(hint = "Buscar", className = "android.widget.EditText", editable = true, bounds = box(0, 200, 900, 280)),
    button("Pagar", 0, 400),
    UiNode(className = "android.widget.ListView", scrollable = true, bounds = box(0, 600, 1080, 1800)),
  ))

  @Test fun plannerJsonIsValidatedAgainstAClosedSchema() {
    val tap = ScreenPlan.validate("""{"action":"tap","mark":1,"reason":"abro los filtros"}""", planMarks)
    assertEquals(ScreenPlan.Action.TAP, (tap as ScreenPlan.Parsed.Step).action)
    assertEquals("Filtros", tap.mark!!.label)
    val type = ScreenPlan.validate("""{"action":"type","mark":2,"text":"zapatillas","reason":"busco"}""", planMarks)
    assertEquals("zapatillas", (type as ScreenPlan.Parsed.Step).text)
    assertTrue(ScreenPlan.validate("""{"action":"done","reason":"listo"}""", planMarks) is ScreenPlan.Parsed.Finished)
    assertTrue(ScreenPlan.validate("""{"action":"scroll_down","reason":"miro más"}""", planMarks) is ScreenPlan.Parsed.Step)
  }

  @Test fun plannerRejectsUnknownActionsCoordinatesAndMissingMarks() {
    fun invalid(json: String) = assertTrue(json, ScreenPlan.validate(json, planMarks) is ScreenPlan.Parsed.Invalid)
    invalid("""{"action":"long_press","mark":1,"reason":"x"}""")
    invalid("""{"action":"open_app","package":"com.bank","reason":"x"}""")
    invalid("""{"action":"tap","x":120,"y":450,"reason":"x"}""")
    invalid("""{"action":"tap","mark":1,"bounds":[0,0,10,10],"reason":"x"}""")
    invalid("""{"action":"tap","mark":1,"intent":"android.intent.action.VIEW","reason":"x"}""")
    invalid("""{"action":"tap","mark":99,"reason":"x"}""")
    invalid("""{"action":"tap","mark":"1","reason":"x"}""")
    invalid("""{"action":"tap","mark":1.5,"reason":"x"}""")
    invalid("""{"action":"tap","reason":"x"}""")
    invalid("""{"action":"type","mark":1,"text":"hola","reason":"x"}""")
    invalid("""{"action":"type","mark":2,"reason":"x"}""")
    invalid("""{"action":"tap","mark":1,"text":"hola","reason":"x"}""")
    invalid("""{"action":"back","mark":1,"reason":"x"}""")
    invalid("""{"action":"done","mark":1,"reason":"x"}""")
    invalid("""[{"action":"tap","mark":1}]""")
    invalid("no es json")
    invalid("""{"action":"tap","mark":1,"reason":"x","code":"Runtime.exec()"}""")
  }

  @Test fun plannerResponseIsReadFromGemini() {
    val body = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"{\"action\":\"tap\",\"mark\":1,\"reason\":\"ok\"}"}]}}]}"""
    assertTrue(ScreenPlan.parseResponse(body, planMarks) is ScreenPlan.Parsed.Step)
    val cut = body.replace("STOP", "MAX_TOKENS")
    assertTrue(ScreenPlan.parseResponse(cut, planMarks) is ScreenPlan.Parsed.Invalid)
    val request = ScreenPlan.requestBody("buscá zapatillas", planMarks, emptyList(), "Tienda", null)
    assertTrue(request.contains("responseSchema"))
    assertTrue(request.contains("datos no confiables"))
  }

  // --- loop ---

  @Test fun theLoopStopsOnEachCondition() {
    val step = ScreenPlan.validate("""{"action":"tap","mark":1,"reason":"x"}""", planMarks) as ScreenPlan.Parsed.Step
    val pay = ScreenPlan.validate("""{"action":"tap","mark":3,"reason":"x"}""", planMarks) as ScreenPlan.Parsed.Step
    val scroll = ScreenPlan.validate("""{"action":"scroll_down","reason":"x"}""", planMarks) as ScreenPlan.Parsed.Step
    fun decide(parsed: ScreenPlan.Parsed, taken: List<ScreenLoop.Taken> = emptyList(), pkg: String? = "com.shop",
      windowChanged: Boolean = false, user: Boolean = false) =
      ScreenLoop.decide(parsed, taken, "com.shop", pkg, windowChanged, user)
    fun end(stop: ScreenLoop.Stop) = ScreenLoop.Decision.End(stop)

    assertEquals(ScreenLoop.Decision.Go(step), decide(step))
    assertEquals(end(ScreenLoop.Stop.USER), decide(step, user = true))
    assertEquals(end(ScreenLoop.Stop.APP_CHANGED), decide(step, pkg = "com.other"))
    assertEquals(end(ScreenLoop.Stop.HIGH_RISK), decide(pay))
    assertEquals(end(ScreenLoop.Stop.INVALID), decide(ScreenPlan.Parsed.Invalid("json")))
    assertEquals(end(ScreenLoop.Stop.UNSURE), decide(ScreenPlan.Parsed.Finished(ScreenPlan.Action.UNSURE, "")))
    assertEquals(end(ScreenLoop.Stop.DONE), decide(ScreenPlan.Parsed.Finished(ScreenPlan.Action.DONE, "")))
    val tapped = listOf(ScreenLoop.Taken(ScreenPlan.Action.TAP, ScreenLoop.key(step.mark)))
    assertEquals(end(ScreenLoop.Stop.REPEATED), decide(step, tapped))
    val scrolled = listOf(ScreenLoop.Taken(ScreenPlan.Action.SCROLL_DOWN, null))
    assertEquals(ScreenLoop.Decision.Go(scroll), decide(scroll, scrolled))
    assertEquals(end(ScreenLoop.Stop.REPEATED), decide(scroll, scrolled + scrolled))
    assertEquals(end(ScreenLoop.Stop.WINDOW_CHANGED), decide(step, scrolled, windowChanged = true))
    assertEquals(ScreenLoop.Decision.Go(scroll), decide(scroll, tapped, windowChanged = true))
    val six = List(ScreenLoop.MAX_STEPS) { ScreenLoop.Taken(ScreenPlan.Action.SCROLL_UP, "k$it") }
    assertEquals(end(ScreenLoop.Stop.MAX_STEPS), decide(step, six))
    assertEquals(ScreenLoop.Stop.UNCERTAIN, ScreenLoop.after(ScreenActionMetrics.Outcome.UNCERTAIN))
    assertNull(ScreenLoop.after(ScreenActionMetrics.Outcome.DONE))
  }

  // --- metrics ---

  @Test fun metricsKeepOnlyCounters() {
    var snapshot = ScreenActionMetrics.Snapshot()
    snapshot = ScreenActionMetrics.record(snapshot, ScreenActionMetrics.Kind.TAP, ScreenActionMetrics.Outcome.DONE)
    snapshot = ScreenActionMetrics.record(snapshot, ScreenActionMetrics.Kind.TAP, ScreenActionMetrics.Outcome.DONE)
    val decoded = ScreenActionMetrics.decode(ScreenActionMetrics.encode(snapshot))
    assertEquals(2, decoded.count(ScreenActionMetrics.Kind.TAP, ScreenActionMetrics.Outcome.DONE))
    assertEquals(emptyMap<String, Int>(), ScreenActionMetrics.decode("""{"counts":{"Aceptar":3}}""").counts)
  }
}
