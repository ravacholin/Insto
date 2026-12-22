package com.example.phone

import com.example.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The music of a Spotify request: the person's aliases and catalog ([MusicNameResolver]), the tolerant search
 * ([SpotifyLookup]), «¿Cuál?» when the best option is a doubt, and the bounded recovery (a second listening and a few
 * more searches, judged against what was heard). Moved out of [SpotifyService]: it resolves content and never touches
 * a player ([SpotifyPlayers]).
 */
internal class SpotifyMusicResolver(
  private val api: SpotifyWebApi,
  private val memory: SpotifyMusicMemory,
  private val clock: () -> Long,
) {
  /**
   * 1.54.0: alias y catálogo personal ([MusicNameResolver]), la búsqueda tolerante ([SpotifyLookup]) y, si la mejor
   * opción es una duda, «¿Cuál?» en el panel ([SpotifyMusicMemory.choose]) fuera del tiempo de la búsqueda.
   *
   * 1.57.0: el camino habitual no cambia (las mismas búsquedas); las opciones del catálogo personal entran sin costar un
   * pedido. Si nada convence y la recuperación está activa ([MusicRecognitionSettings.recovery]), un solo presupuesto
   * ([MusicRecoveryBudget]) para: una segunda escucha del audio original de este mismo pedido con un prompt musical
   * corto ([SpotifyMusicMemory.rehear]) y unas pocas búsquedas más (lo oído la segunda vez, variantes de escritura,
   * título y artista por separado), siempre juzgadas contra lo oído de verdad ([MusicJudge]). Lo que la persona rechazó
   * no vuelve por ningún camino. Sin una opción confiable se pregunta; sin respuesta, con «Ninguna» o sin opciones, no
   * suena nada ([SpotifyProblem.UNCHOSEN], [SpotifyProblem.NOT_FOUND]).
   */
  suspend fun resolve(active: SpotifyAuthorized, music: PhoneCommand.MusicSearch, run: SpotifyRun): SpotifyLink {
    val attempt = active.attempt
    val heard = MusicNameResolver.heardName(music)
    val settings = runCatching { memory.settings() }.getOrDefault(MusicRecognitionSettings.DEFAULT)
    // «No era esto» y el mismo nombre otra vez: no se repite lo que sonó; ni el alias que lo eligió ni la duda en silencio.
    val rejectedNow = MusicLearning.rejected(heard)
    val aliases = runCatching { memory.aliases() }.getOrDefault(emptyList())
    val rejected = (MusicAliases.rejectedUris(aliases, heard) + setOfNotNull(rejectedNow?.takeIf { it.isNotBlank() }))
    // 1.56.0: «Reintentar» (o la misma frase) después de un pedido que no pudo sonar: exactamente el mismo contenido.
    val retry = if (rejectedNow == null) SpotifyRetryMemory.take(music)?.takeIf { it.uri !in rejected }
      else null.also { SpotifyRetryMemory.clear() }
    if (retry != null) {
      runCatching { memory.trace(MusicTrace(MusicRequestText.what(music)).apply { decision = "reintento"; score = 1.0; chosen = retry; reason = "reintento" }) }
      MusicLearning.played(heard, retry)
      runCatching { memory.release(music) }
      return retry
    }
    val catalog = runCatching { memory.catalog() }.getOrDefault(MusicCatalog.EMPTY)
    val resolution = MusicNameResolver.resolve(music, catalog, aliases, rejected)
    val trace = MusicTrace(MusicRequestText.what(music)).apply {
      corrections = resolution.corrections
      kind = music.kind
      local = resolution.local.size
      this.rejected = rejected.size
      alias = resolution.corrections.any { it.source == MusicCorrection.Source.ALIAS }
    }
    val started = clock()
    var learned: MusicCandidate? = null
    var asked = false
    try {
      val direct = resolution.direct?.takeIf { it.uri !in rejected && rejectedNow == null }
      val chosen: SpotifyLink = direct?.also {
        val fromAlias = resolution.directSource == MusicCorrection.Source.ALIAS
        trace.decision = if (fromAlias) "alias" else "catálogo"
        trace.score = 1.0
        trace.origin = if (fromAlias) MusicOrigin.ALIAS else MusicOrigin.CATALOG
        trace.alias = fromAlias
        trace.reason = if (fromAlias) "alias confirmado con su contenido" else "único nombre exacto del catálogo"
      } ?: run {
        run.progress(SpotifyProgress.SEARCHING)
        val search = SpotifyLookup(SpotifyPkce.PLAYLISTS in active.token.scopes, catalog) { api.catalogFor(active, it) }
        // 1.57.0: si el catálogo corrigió el nombre en silencio, lo pedido de verdad también se busca (al mismo tiempo,
        // sin sumar espera) y todo se juzga contra lo oído: el historial nunca impone un artista conocido sobre otro
        // que existe con el nombre pedido («Bilardo» no es «Billordo» aunque se escuche mucho a Billordo).
        val catalogFix = resolution.corrections.any { it.source == MusicCorrection.Source.CATALOG }
        var original: List<MusicCandidate> = emptyList()
        val lookup = attempt.measure(SpotifyStage.CATALOG) { coroutineScope {
          val heardSearch = if (!catalogFix) null else async {
            try {
              SpotifyLookup(SpotifyPkce.PLAYLISTS in active.token.scopes, catalog) { api.catalogFor(active, it) }.lookup(music)
            } catch (e: SpotifyApiException) {
              if (e.failure.problem in setOf(SpotifyProblem.EXPIRED, SpotifyProblem.UNLINKED)) throw e
              MusicLookup()
            }
          }
          var found = search.lookup(resolution.command)
          // La sugerencia del catálogo que quedó en duda se busca también y nunca gana en silencio.
          resolution.doubt?.let { alternative ->
            found += MusicLookup(search.lookup(alternative).ranked.map {
              it.copy(score = minOf(it.score * resolution.doubtScore, MusicThresholds.SILENT - 0.01), exact = false,
                similarity = minOf(it.similarity * resolution.doubtScore, MusicThresholds.SILENT - 0.01))
            })
          }
          heardSearch?.await()?.let { original = it.ranked; trace.extraSearches += it.searches }
          found
        } }
        trace.stages["busqueda"] = clock() - started
        val usual = search.searches
        var pool = (lookup.ranked + original + resolution.local).filter { it.link.uri !in rejected }
        if (catalogFix) pool = pool.map { MusicJudge.against(music, it) }
        var decision = MusicChoicePolicy.decide(pool)
        trace.firstDecision = decisionName(decision)
        if (decision !is MusicChoicePolicy.Decision.Play && settings.recovery) {
          pool = recover(music, resolution, catalog, aliases, rejected, pool, search, settings, trace)
          decision = MusicChoicePolicy.decide(pool)
        }
        trace.extraSearches += search.searches - usual
        // Después de «No era esto» con el mismo nombre, lo que quede se pregunta: nunca otra cosa en silencio.
        if (rejectedNow != null && decision is MusicChoicePolicy.Decision.Play)
          decision = MusicChoicePolicy.Decision.Ask(MusicChoicePolicy.options(pool).ifEmpty { listOf(decision.candidate) })
        when (decision) {
          is MusicChoicePolicy.Decision.Play -> {
            val best = decision.candidate
            trace.chose(best, MusicChoicePolicy.rank(pool))
            trace.decision = when {
              best.origin == MusicOrigin.REHEARD || best.origin == MusicOrigin.RECOVERY -> "recuperado"
              resolution.corrections.isEmpty() -> "reproducir"
              else -> "corregido"
            }
            trace.reason = if (best.exact) "nombre exacto sin otro igual" else "parecido alto y lejos de la segunda"
            if (best.origin == MusicOrigin.REHEARD || best.origin == MusicOrigin.RECOVERY) learned = best
            best.link
          }
          is MusicChoicePolicy.Decision.Ask -> {
            asked = true
            ask(decision.options, pool, trace, attempt).also { learned = it }.link
          }
          MusicChoicePolicy.Decision.Undecided -> {
            val options = MusicChoicePolicy.options(pool)
            if (options.isNotEmpty()) {
              asked = true
              ask(options, pool, trace, attempt).also { learned = it }.link
            } else {
              trace.decision = "sin resultado"
              trace.reason = "nada se parece lo suficiente"
              spotifyFail(SpotifyProblem.NOT_FOUND, SpotifyStage.CATALOG, attempt)
            }
          }
        }
      }
      trace.chosen = chosen
      MusicLearning.played(heard, chosen)
      if (settings.learning) {
        // «No, mejor …» o la frase oída corregida: lo que se había oído pasa a nombrar lo que se eligió ahora.
        val before = MusicLearning.take(heard)
        trace.correctedFrom = before
        val now = System.currentTimeMillis()
        fun alias(from: String) = MusicAlias(from, chosen.title.orEmpty(), chosen.uri, chosen.artist, now, kindOf(chosen.uri))
        before?.let { runCatching { memory.learn(alias(it)) } }
        // Elegido tocando: confirmado. Recuperado sin preguntar: solo una inferencia, que nunca se confirma sola.
        if (learned != null && before == null) runCatching {
          if (asked) memory.learn(alias(heard)) else if (!MusicSimilarity.exact(heard, chosen.title)) memory.infer(alias(heard))
        }
        if (asked || before != null) runCatching { memory.confirmed(chosen) }
      } else MusicLearning.take(heard)
      return chosen
    } finally {
      trace.stages["total"] = clock() - started
      runCatching { memory.release(music) }
      runCatching { memory.trace(trace) }
    }
  }

  private fun kindOf(uri: String): MusicKind? = when (MusicCatalogEntry.kindOf(uri)) {
    MusicCatalogEntry.Kind.ARTIST -> MusicKind.ARTIST
    MusicCatalogEntry.Kind.TRACK -> MusicKind.TRACK
    MusicCatalogEntry.Kind.ALBUM -> MusicKind.ALBUM
    MusicCatalogEntry.Kind.PLAYLIST -> MusicKind.PLAYLIST
    null -> null
  }

  private fun decisionName(decision: MusicChoicePolicy.Decision) = when (decision) {
    is MusicChoicePolicy.Decision.Play -> "reproducir"
    is MusicChoicePolicy.Decision.Ask -> "preguntar"
    MusicChoicePolicy.Decision.Undecided -> "sin decidir"
  }

  /** «¿Cuál?»: lo tocado; sin respuesta o con «Ninguna», no suena nada ([SpotifyProblem.UNCHOSEN]). */
  private suspend fun ask(options: List<MusicCandidate>, pool: List<MusicCandidate>, trace: MusicTrace, attempt: SpotifyAttempt): MusicCandidate {
    val start = clock()
    val index = try {
      attempt.measure(SpotifyStage.CHOICE) { runCatchingCancellable { memory.choose(options) }.getOrNull() }
    } finally {
      trace.stages["eleccion"] = clock() - start
    }
    val picked = index?.takeIf { it in options.indices }?.let(options::get)
    if (picked == null) {
      trace.decision = "duda sin respuesta"
      trace.score = options.firstOrNull()?.similarity
      trace.reason = "sin elección: no se reproduce la primera por descarte"
      spotifyFail(SpotifyProblem.UNCHOSEN, SpotifyStage.CHOICE, attempt)
    }
    trace.chose(picked, MusicChoicePolicy.rank(pool))
    trace.decision = "elegido"
    trace.reason = if (options.size == 1) "confirmado por la persona" else "elegido entre ${options.size} opciones"
    return picked
  }

  /**
   * La recuperación progresiva (1.57.0), dentro de un solo [MusicRecoveryBudget]: (1) sin red, las variantes de lo
   * oído contra el catálogo personal; (2) la segunda escucha, una sola, si hay audio de este pedido y la habilita
   * [MusicRecognitionSettings.rehear]; (3) unas pocas búsquedas más, deduplicadas por [SpotifyLookup]. Cada opción nueva
   * se juzga contra lo oído (y la segunda escucha solo suma un poco, [MusicJudge.supported]). Un 429 o un error de red
   * cortan la recuperación y queda lo que ya había; una autorización vencida sigue su camino habitual.
   */
  private suspend fun recover(
    music: PhoneCommand.MusicSearch,
    resolution: MusicResolution,
    catalog: MusicCatalog,
    aliases: List<MusicAlias>,
    rejected: Set<String>,
    found: List<MusicCandidate>,
    search: SpotifyLookup,
    settings: MusicRecognitionSettings,
    trace: MusicTrace,
  ): List<MusicCandidate> {
    trace.recovery = true
    val budget = MusicRecoveryBudget(clock)
    val heard = MusicNameResolver.heardName(music)
    var pool = found
    var second: PhoneCommand.MusicSearch? = null
    fun judged(list: List<MusicCandidate>, origin: MusicOrigin) = list.filter { it.link.uri !in rejected }.map {
      val c = MusicJudge.supported(music, second, it)
      if (c.origin == MusicOrigin.REHEARD) c else c.copy(origin = if (it.origin == MusicOrigin.SEARCH) origin else it.origin)
    }

    // (1) Local: el catálogo con las variantes de lo oído.
    val variants = MusicVariants.of(heard)
    trace.variants = variants.size
    for (variant in variants) {
      val command = MusicNameResolver.withName(resolution.command, variant)
      pool = pool + judged(MusicNameResolver.localCandidates(command, catalog), MusicOrigin.RECOVERY)
    }
    trace.stages["local"] = budget.elapsed()
    if (MusicChoicePolicy.decide(pool) is MusicChoicePolicy.Decision.Play) return pool

    // (2) La segunda escucha del audio original de este pedido.
    if (settings.rehear && budget.canRehear()) {
      budget.reheard()
      val references = (MusicChoicePolicy.rank(pool).take(5).map {
        MusicRehearPrompt.Reference(listOfNotNull(it.link.title, it.link.artist?.takeIf { _ -> music.kind == MusicKind.TRACK || music.kind == MusicKind.ALBUM }).joinToString(" - "),
          it.similarity, personal = it.personal)
      } + MusicNameResolver.localCandidates(music, catalog).map { MusicRehearPrompt.Reference(it.link.title.orEmpty(), it.similarity, personal = it.personal) } +
        aliases.filter { it.usable && it.status == MusicAlias.Status.CONFIRMED }.mapNotNull { a ->
          MusicSimilarity.score(heard, a.heard).takeIf { it >= MusicThresholds.DOUBT - 0.15 }?.let { MusicRehearPrompt.Reference(a.canonical, it, confirmed = true) }
        })
      val prompt = MusicRehearPrompt.build(references)
      val start = clock()
      val result = if (prompt == null) null else runCatching {
        memory.rehear(music, prompt, minOf(MusicRecoveryBudget.REHEAR_MILLIS, budget.remaining() - MusicRecoveryBudget.MIN_STEP_MILLIS))
      }.getOrElse { if (it is CancellationException) throw it else MusicRehearing(null, null, 0, "error") }
      trace.stages["segunda_escucha"] = clock() - start
      trace.rehearModel = result?.model
      second = MusicSecondHearing.command(music, result?.text)
      trace.rehear = when {
        prompt == null -> "sin referencias"
        result == null -> "sin audio"
        result.failure != null -> result.failure
        second == null && result.text.isNullOrBlank() -> "vacía"
        second == null -> "igual"
        else -> "distinta"
      }
      second?.let { trace.reheard = MusicNameResolver.heardName(it) }
      // Lo que ya estaba se juzga otra vez con las dos escuchas; y el catálogo con lo oído la segunda vez.
      if (second != null) {
        pool = judged(pool, MusicOrigin.RECOVERY) +
          judged(MusicNameResolver.localCandidates(second!!, catalog), MusicOrigin.REHEARD)
        if (MusicChoicePolicy.decide(pool) is MusicChoicePolicy.Decision.Play) return pool
      }
    }

    // (3) Unas pocas búsquedas más: lo oído la segunda vez, las variantes, el título y el artista por separado.
    val queries = buildList {
      second?.let(::add)
      variants.forEach { add(MusicNameResolver.withName(resolution.command, it)) }
      if ((music.kind == MusicKind.TRACK || music.kind == MusicKind.ALBUM) && music.artist != null)
        add(music.copy(artist = null, query = heard))
      if (music.kind == MusicKind.AUTO) MusicSplits.prioritized(music.query, catalog.artists.map { it.name }, 1).forEach {
        add(music.copy(kind = MusicKind.TRACK, title = it.title, artist = it.artist, query = "${it.title} ${it.artist}"))
      }
    }.distinctBy { MusicPhonetics.fold(it.kind.name + " " + it.query + " " + it.artist.orEmpty()) }
      .filter { it.query != resolution.command.query || it.kind != resolution.command.kind }
    val start = clock()
    for (query in queries) {
      if (!budget.canSearch()) break
      budget.searched()
      val more = try {
        withTimeoutOrNull(budget.remaining()) { search.lookup(query) } ?: break
      } catch (e: SpotifyApiException) {
        if (e.failure.problem in setOf(SpotifyProblem.EXPIRED, SpotifyProblem.UNLINKED)) throw e
        break
      }
      pool = pool + judged(more.ranked, if (query == second) MusicOrigin.REHEARD else MusicOrigin.RECOVERY)
      if (MusicChoicePolicy.decide(pool) is MusicChoicePolicy.Decision.Play) break
    }
    trace.stages["busquedas_extra"] = clock() - start
    return pool
  }

}
