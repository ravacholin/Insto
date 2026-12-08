package com.example.phone

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Playback requests (1.50.0) through a double of Android ([MediaPlaybackPort]) on virtual time: what is sent, when
 * another mechanism is tried, and the verdict. Simulated sessions: this proves Insto's logic, never Spotify's behavior.
 */
class MediaPlaybackTest {
  private val spotify = MediaApp.SPOTIFY.packageName
  /** Spotify without the account: what does not play says how to make it play (1.50.1). */
  private val HINT = " Spotify no reproduce lo que le piden otras apps: para que lo haga, conectá tu cuenta en Ajustes › Spotify."
  private val youtube = MediaApp.YOUTUBE.packageName
  private val billordo = PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY)
  private val billordoArtist = PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY, MusicKind.ARTIST, artist = "Billordo")

  private fun session(pkg: String, state: Int?, title: String? = null, artist: String? = null, search: Boolean = true) =
    SessionView(pkg, state, if (search) PlaybackStates.ACTION_PLAY_FROM_SEARCH else 0L, title, artist)

  private fun spotify(state: Int?, title: String? = null, artist: String? = null, search: Boolean = true) =
    session(spotify, state, title, artist, search)

  private class FakePort(private val clock: () -> Long) : MediaPlaybackPort {
    var access = true
    val sessions = mutableListOf<SessionView>()
    val installedApps = mutableSetOf(MediaApp.SPOTIFY.packageName, MediaApp.YOUTUBE.packageName)
    var resolution: IntentResolution = IntentResolution.App(MediaApp.SPOTIFY.packageName)
    var intentStarts = true
    var canListen = true
    val intents = mutableListOf<NativeIntentSpec>()
    val fromSearch = mutableListOf<Triple<String, String, Map<String, String>>>()
    val searches = mutableListOf<Pair<MediaApp, String>>()
    val logs = mutableListOf<String>()
    var openWatches = 0
    var onIntent: FakePort.() -> Unit = {}
    var onFromSearch: FakePort.() -> Unit = {}
    var account = false
    var answer: suspend () -> LinkLookup = { LinkLookup.NotFound }
    val links = mutableListOf<String>()
    var onLink: FakePort.() -> Unit = {}
    private val listeners = mutableListOf<() -> Unit>()

    fun update(block: MutableList<SessionView>.() -> Unit) {
      sessions.block()
      listeners.toList().forEach { it() }
    }

    override fun read() = if (access) PlaybackReading(true, sessions.toList()) else PlaybackReading.NO_ACCESS
    override fun installed(packageName: String) = packageName in installedApps
    override fun resolve(spec: NativeIntentSpec) = resolution
    override fun startIntent(spec: NativeIntentSpec): Boolean {
      intents += spec
      if (intentStarts) onIntent()
      return intentStarts
    }
    override fun playFromSearch(packageName: String, query: String, extras: Map<String, String>): Boolean {
      if (sessions.none { it.packageName == packageName && it.canPlayFromSearch }) return false
      fromSearch += Triple(packageName, query, extras)
      onFromSearch()
      return true
    }
    override fun openSearch(app: MediaApp, query: String): Boolean { searches += app to query; return true }
    override fun watch(packageName: String?, onChange: () -> Unit): AutoCloseable? {
      if (!canListen) return null
      listeners += onChange
      openWatches++
      return AutoCloseable { listeners -= onChange; openWatches-- }
    }
    override fun now() = clock()
    override fun log(line: String) { logs += line }
    override fun linked() = account
    override suspend fun lookup(command: PhoneCommand.MusicSearch) = answer()
    override fun openLink(uri: String, packageName: String): Boolean { links += uri; onLink(); return true }
  }

  private fun TestScope.port() = FakePort { testScheduler.currentTime }

  /** Sends [command] and, when there is something to wait for, follows it as the verifier does. */
  private suspend fun TestScope.play(port: FakePort, command: PhoneCommand.MusicSearch = billordo): Pair<PhoneActionResult, Observation> {
    val coordinator = MediaPlaybackCoordinator(port, backgroundScope)
    val result = coordinator.start(command)
    val observation = if (OutcomeSettling.timeoutMillis(command, result) > 0) coordinator.follow(command, result)
      else ActionOutcomeRules.judge(command, null, null, result)
    return result to observation
  }

  /** The app reacts [after] ms later. */
  private fun TestScope.later(after: Long, port: FakePort, block: MutableList<SessionView>.() -> Unit) {
    backgroundScope.launch { delay(after); port.update(block) }
  }

  // 1. Spotify closed: the intent starts it, it publishes its session and plays.
  @Test fun closedSpotifyIsStartedByTheIntentAndThePlaybackIsConfirmed() = runTest {
    val port = port()
    port.onIntent = { later(2_000, this) { add(spotify(PlaybackStates.PLAYING, "Tema uno", "Billordo")) } }
    val (result, observation) = play(port)
    assertEquals(PhoneActionOutcome.HANDOFF, result.outcome)
    assertEquals(1, port.intents.size)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertEquals("Reproduciendo «Tema uno» de Billordo en Spotify.", observation.detail)
    assertTrue("ended as soon as it was confirmed", testScheduler.currentTime < 3_000)
    assertEquals(0, port.openWatches)
  }

  // 2. Spotify open without a media session: sent, nothing to verify, nothing else tried.
  @Test fun anAppThatNeverPublishesASessionIsReportedAsUnverifiable() = runTest {
    val port = port()
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.NOT_OBSERVABLE, observation.verdict)
    assertEquals("Envié la solicitud a Spotify, pero no pude verificar la reproducción." + HINT, observation.detail)
    assertEquals(1, port.intents.size)
    assertTrue(port.fromSearch.isEmpty() && port.searches.isEmpty())
    assertTrue(testScheduler.currentTime <= MediaPlaybackCoordinator.PLAYBACK_MILLIS + OutcomeSettling.POLL_MILLIS)
  }

  // 3 and 9. Spotify open and paused with a session that declares playFromSearch: the session, no screen opened.
  @Test fun aPausedCompatibleSessionGetsTheOrderDirectlyWithoutOpeningTheApp() = runTest {
    val port = port()
    port.update { add(spotify(PlaybackStates.PAUSED, "Otro tema", "Otra banda")) }
    port.onFromSearch = { later(800, this) { set(0, spotify(PlaybackStates.PLAYING, "Tema dos", "Billordo")) } }
    val (result, observation) = play(port, billordoArtist)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertEquals(ExecutionAttribution.CAUSED, observation.attribution)
    assertEquals(1, port.fromSearch.size)
    assertTrue("no intent", port.intents.isEmpty())
    assertNull(result.launchedAppPackage)
    val extras = port.fromSearch.single().third
    assertEquals(MediaPlaybackExtras.FOCUS_ARTIST, extras[MediaPlaybackExtras.FOCUS])
    assertEquals("Billordo", extras[MediaPlaybackExtras.ARTIST])
    assertEquals("Billordo", extras[MediaPlaybackExtras.QUERY])
  }

  // 4. Spotify playing another artist: the session changes to the one asked.
  @Test fun spotifyPlayingAnotherArtistSwitchesAndIsConfirmed() = runTest {
    val port = port()
    port.update { add(spotify(PlaybackStates.PLAYING, "Mariposa tecknicolor", "Fito Páez")) }
    port.onFromSearch = { later(1_200, this) { set(0, spotify(PlaybackStates.PLAYING, "Canción de Billordo", "Billordo")) } }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertEquals(1, port.fromSearch.size)
  }

  // 5. Spotify already playing the artist asked: nothing is sent, nothing restarts.
  @Test fun whatAlreadyPlaysIsNotSentAgain() = runTest {
    val port = port()
    port.update { add(spotify(PlaybackStates.PLAYING, "Tema tres", "Billordo")) }
    val (result, observation) = play(port, billordoArtist)
    assertEquals(PhoneActionOutcome.COMPLETED, result.outcome)
    assertTrue(result.verifiedLocally)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertTrue(port.intents.isEmpty() && port.fromSearch.isEmpty() && port.searches.isEmpty())
    assertEquals("Ya está sonando «Tema tres» de Billordo en Spotify.", result.message)
  }

  // 6. The app takes the intent and plays it.
  @Test fun theIntentIsUsedWhenTheSessionCannotSearchAndItPlays() = runTest {
    val port = port()
    port.update { add(spotify(PlaybackStates.PAUSED, search = false)) }
    port.onIntent = { later(1_500, this) { set(0, spotify(PlaybackStates.PLAYING, "Tema uno", "Billordo", search = false)) } }
    val (result, observation) = play(port)
    assertEquals(spotify, result.launchedAppPackage)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertEquals(1, port.intents.size)
    assertTrue(port.fromSearch.isEmpty())
  }

  // 7. The app takes the intent, shows the results and stays paused: not started, and no second search screen.
  @Test fun anAcceptedIntentThatNeverPlaysIsNotStarted() = runTest {
    val port = port()
    port.onIntent = { later(1_000, this) { add(spotify(PlaybackStates.PAUSED, search = false)) } }
    val (result, observation) = play(port)
    assertEquals(PhoneActionOutcome.HANDOFF, result.outcome)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertEquals("Spotify no inició la reproducción." + HINT, observation.detail)
    assertEquals(1, port.intents.size)
    assertTrue("the intent already showed Spotify", port.searches.isEmpty())
  }

  // 8. Spotify does not resolve the intent and has no session: its search, never presented as playback.
  @Test fun anUnresolvedIntentOpensTheSearchAndReportsTheFailure() = runTest {
    val port = port()
    port.resolution = IntentResolution.None
    val (result, observation) = play(port)
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertEquals(listOf(MediaApp.SPOTIFY to "Billordo"), port.searches)
    assertEquals("Spotify no admite esta orden de reproducción directa. Te abrí la búsqueda de Billordo.", result.message)
    assertTrue(port.intents.isEmpty())
    assertEquals(PlaybackMechanism.SEARCH, PlaybackDispatch.of(result.executionData)!!.mechanism)
  }

  // 10. A session that does not declare playFromSearch, and no intent: its search, with that reason.
  @Test fun aSessionWithoutPlayFromSearchAndNoIntentFallsBackToTheSearch() = runTest {
    val port = port()
    port.resolution = IntentResolution.None
    port.update { add(spotify(PlaybackStates.PAUSED, search = false)) }
    val plan = MediaPlaybackPlanner.choose(billordo, port.read(), true, IntentResolution.None)
    assertEquals(PlaybackPlan.Search(PlaybackFailure.UNSUPPORTED), plan)
    val (result, _) = play(port)
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue(port.fromSearch.isEmpty())
    assertEquals(1, port.searches.size)
  }

  // 11. A session that appears late (cold start) and does not play by itself: one playFromSearch on it.
  @Test fun aLateSessionGetsOneOrderAfterItsGraceAndThenPlays() = runTest {
    val port = port()
    port.onIntent = { later(3_000, this) { add(spotify(PlaybackStates.PAUSED)) } }
    port.onFromSearch = { later(700, this) { set(0, spotify(PlaybackStates.PLAYING, "Tema uno", "Billordo")) } }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertEquals(1, port.intents.size)
    assertEquals(1, port.fromSearch.size)
    assertTrue("waited for the session's grace", testScheduler.currentTime >= 3_000 + PlaybackRecoveryPolicy.SESSION_GRACE_MILLIS)
    assertTrue(port.logs.any { "recuperacion=session" in it })
  }

  // 12. The app starts playing by itself just before another mechanism was due: nothing else is sent.
  @Test fun aPlaybackThatStartsLateIsNeverInterruptedByARecovery() = runTest {
    val port = port()
    port.onIntent = {
      later(1_000, this) { add(spotify(PlaybackStates.PAUSED)) }
      later(2_400, this) { set(0, spotify(PlaybackStates.PLAYING, "Tema uno", "Billordo")) }
    }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertTrue(port.fromSearch.isEmpty())
  }

  // 12 (bis). Playback starting while the recovery is being sent ends the wait, without a second recovery.
  @Test fun aPlaybackThatStartsDuringTheRecoveryIsConfirmedOnce() = runTest {
    val port = port()
    port.onIntent = { later(500, this) { add(spotify(PlaybackStates.PAUSED)) } }
    port.onFromSearch = { sessions[0] = spotify(PlaybackStates.PLAYING, "Tema uno", "Billordo") }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertEquals(1, port.fromSearch.size)
    assertEquals(1, port.intents.size)
  }

  // 13. Buffering until the end: playing is not confirmed, and nothing interrupts the load.
  @Test fun bufferingIsATransitionNotAFailureAndIsNeverInterrupted() = runTest {
    val port = port()
    port.update { add(spotify(PlaybackStates.PAUSED)) }
    port.onFromSearch = { later(300, this) { set(0, spotify(PlaybackStates.BUFFERING, "Tema uno", "Billordo")) } }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.INDETERMINATE, observation.verdict)
    assertTrue(observation.detail, "cargando" in observation.detail)
    assertTrue("no intent over a loading session", port.intents.isEmpty())
    assertEquals(1, port.fromSearch.size)
  }

  // 14. Playing without metadata: active playback whose content cannot be confirmed.
  @Test fun playbackWithoutMetadataIsNotConfirmed() = runTest {
    val port = port()
    port.onIntent = { later(1_000, this) { add(spotify(PlaybackStates.PLAYING)) } }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.INDETERMINATE, observation.verdict)
    assertTrue(observation.detail, "no informa qué suena" in observation.detail)
  }

  // 15. It plays something else than the artist asked.
  @Test fun anotherArtistPlayingIsWrongContentNotSuccess() = runTest {
    val port = port()
    port.update { add(spotify(PlaybackStates.PAUSED)) }
    port.onFromSearch = { later(500, this) { set(0, spotify(PlaybackStates.PLAYING, "Persiana americana", "Soda Stereo")) } }
    val (_, observation) = play(port, billordoArtist)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertEquals("Spotify está reproduciendo otra cosa: «Persiana americana» de Soda Stereo." + HINT, observation.detail)
    assertTrue(port.logs.any { "contenido_distinto" in it })
  }

  // 16 and 17. Several sessions, YouTube playing what was asked: only Spotify's session counts and is touched.
  @Test fun youtubePlayingIsNeverControlledNorTakenAsSpotifysPlayback() = runTest {
    val port = port()
    port.update {
      add(session(youtube, PlaybackStates.PLAYING, "Billordo en vivo", "Billordo"))
      add(spotify(PlaybackStates.PAUSED))
    }
    val (_, observation) = play(port)
    assertTrue(port.fromSearch.all { it.first == spotify })
    assertEquals(1, port.fromSearch.size)
    assertTrue(port.intents.all { it.preferredPackage == spotify })
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertEquals("Spotify no inició la reproducción." + HINT, observation.detail)
  }

  // 18. Without notification access: the intent goes, the verdict says why it cannot be checked, at once.
  @Test fun withoutNotificationAccessTheRequestIsSentAndCannotBeVerified() = runTest {
    val port = port()
    port.access = false
    val (result, observation) = play(port)
    assertEquals(PhoneActionOutcome.HANDOFF, result.outcome)
    assertEquals(1, port.intents.size)
    assertEquals(OutcomeVerdict.NOT_OBSERVABLE, observation.verdict)
    assertEquals("Envié la solicitud a Spotify, pero necesito acceso a las sesiones multimedia para verificar la reproducción. " +
      "Spotify no reproduce lo que le piden otras apps: para que lo haga, conectá tu cuenta en Ajustes › Spotify.", observation.detail)
    assertEquals(0L, testScheduler.currentTime)
  }

  // 19. Spotify not installed: refused, and never YouTube instead.
  @Test fun spotifyNotInstalledIsRefusedWithoutSwitchingApps() = runTest {
    val port = port()
    port.installedApps.remove(spotify)
    port.resolution = IntentResolution.None
    val (result, observation) = play(port)
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertEquals("La app Spotify no está instalada en este teléfono.", result.message)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertTrue(port.intents.isEmpty() && port.fromSearch.isEmpty() && port.searches.isEmpty())
  }

  // 20. Offline: the session reports an error; no other mechanism is tried over it.
  @Test fun anAppThatReportsAnErrorFailsWithoutRecovery() = runTest {
    val port = port()
    port.onIntent = { later(1_000, this) { add(spotify(PlaybackStates.ERROR)) } }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertTrue(observation.detail, "error" in observation.detail)
    assertTrue(port.fromSearch.isEmpty())
  }

  // 21. «Reproducí Billordo» and then «Pausá Spotify»: the follow-up stops, nothing more is sent.
  @Test fun aPauseCancelsThePendingFollowUpAndItsRecovery() = runTest {
    val port = port()
    port.onIntent = { later(1_000, this) { add(spotify(PlaybackStates.PAUSED)) } }
    backgroundScope.launch { delay(1_200); MediaPlaybackGate.supersede("orden pause") }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.INDETERMINATE, observation.verdict)
    assertTrue(observation.detail, "otra orden multimedia" in observation.detail)
    assertTrue("no late recovery", port.fromSearch.isEmpty())
    assertTrue(port.searches.isEmpty())
    assertEquals(0, port.openWatches)
    assertTrue(testScheduler.currentTime < 1_500)
  }

  // 22. «Poné Billordo» and then «Poné Cerati»: the first one stops; only the second is followed.
  @Test fun aNewPlaybackRequestReplacesThePendingOne() = runTest {
    val port = port()
    val coordinator = MediaPlaybackCoordinator(port)
    val first = coordinator.start(billordo)
    val cerati = PhoneCommand.MusicSearch("Cerati", MediaApp.SPOTIFY)
    val second = coordinator.start(cerati)
    assertEquals(OutcomeVerdict.INDETERMINATE, coordinator.follow(billordo, first).verdict)
    port.update { add(spotify(PlaybackStates.PLAYING, "Crimen", "Gustavo Cerati")) }
    assertEquals(OutcomeVerdict.VERIFIED, coordinator.follow(cerati, second).verdict)
    assertEquals(2, port.intents.size)
  }

  // 23. Nothing plays within the budget after the session's order: the verdict in time, and the search once.
  @Test fun aTimeoutWithoutPlaybackEndsInTimeAndOffersTheSearchOnce() = runTest {
    val port = port()
    port.resolution = IntentResolution.None
    port.update { add(spotify(PlaybackStates.PAUSED)) }
    val (result, observation) = play(port)
    assertEquals(PhoneActionOutcome.HANDOFF, result.outcome)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertEquals("Spotify no inició la reproducción. Te abrí la búsqueda de Billordo en Spotify." + HINT, observation.detail)
    assertEquals(1, port.searches.size)
    assertEquals(1, port.fromSearch.size)
    assertTrue(testScheduler.currentTime <= MediaPlaybackCoordinator.PLAYBACK_MILLIS)
  }

  // 23 (bis). Without Android's signals the state is read at a bounded pace, within the same budget.
  @Test fun withoutSignalsTheStateIsPolledWithinTheBudget() = runTest {
    val port = port()
    port.canListen = false
    port.onIntent = { later(2_000, this) { add(spotify(PlaybackStates.PLAYING, "Tema uno", "Billordo")) } }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertTrue(testScheduler.currentTime < 2_000 + OutcomeSettling.POLL_MILLIS + 1)
  }

  // 29. Spotify «playing» is not a success by itself, and a handoff is never «done».
  @Test fun noFalseConfirmations() = runTest {
    val port = port()
    val result = MediaPlaybackCoordinator(port).start(billordo)
    assertEquals(PhoneActionOutcome.HANDOFF, result.outcome)
    assertFalse(result.verifiedLocally)
    assertEquals("Le pedí a Spotify que reproduzca Billordo. Spotify solo va a mostrar la búsqueda: para que reproduzca, " +
      "conectá tu cuenta en Ajustes › Spotify.", result.message)
    // Right after sending: nothing plays yet.
    assertFalse(ActionOutcomeRules.judge(billordo, null, DeviceReading(playback = port.read()), result).verdict == OutcomeVerdict.VERIFIED)
    val dispatch = PlaybackDispatch.of(result.executionData)!!
    val other = PlaybackReading(true, listOf(spotify(PlaybackStates.PLAYING, "Persiana americana", "Soda Stereo")))
    assertFalse(PlaybackVerification.judge(billordo, dispatch, other).verdict == OutcomeVerdict.VERIFIED)
    assertFalse(PlaybackVerification.judge(billordo, dispatch, PlaybackReading(true, listOf(spotify(PlaybackStates.PLAYING)))).verdict == OutcomeVerdict.VERIFIED)
    assertFalse(PlaybackVerification.judge(billordo, dispatch, null).verdict == OutcomeVerdict.VERIFIED)
    assertEquals(MediaPlaybackCoordinator.PLAYBACK_MILLIS, OutcomeSettling.timeoutMillis(billordo, result))
  }

  // 30. No duplicated orders: the cold start sends one intent and one recovery, nothing more, whatever the signals.
  @Test fun noDuplicatedOrdersWhateverTheSignals() = runTest {
    val port = port()
    port.onIntent = {
      later(500, this) { add(spotify(PlaybackStates.PAUSED)) }
      for (at in 600L..7_000L step 300L) later(at, this) { /* the app reports again and again, nothing changes */ }
    }
    val (_, observation) = play(port)
    assertEquals(1, port.intents.size)
    assertEquals(1, port.fromSearch.size)
    assertTrue("the intent already showed Spotify", port.searches.isEmpty())
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
  }

  @Test fun theDiagnosisNamesEachStageWithoutUserText() = runTest {
    val port = port()
    port.onIntent = { later(3_000, this) { add(spotify(PlaybackStates.PAUSED)) } }
    port.onFromSearch = { later(500, this) { set(0, spotify(PlaybackStates.PLAYING, "Tema uno", "Billordo")) } }
    play(port)
    val sent = port.logs.first()
    for (stage in listOf("pedido=auto/spotify", "estado=acceso:true", "resolucion=app", "mecanismo=intent")) assertTrue(sent, stage in sent)
    val checked = port.logs.last()
    for (stage in listOf("observacion=callbacks", "sesion=aparecio", "recuperacion=session", "veredicto=verified", "-> confirmada")) {
      assertTrue(checked, stage in checked)
    }
    assertTrue(port.logs.none { "Billordo" in it || "Tema uno" in it })
  }

  @Test fun theRequestedAppsDispatchSurvivesItsExecutionData() {
    val dispatch = PlaybackDispatch(7, spotify, PlaybackMechanism.INTENT, true, "app", true, PlaybackStates.PAUSED, "x|y", 1, true, 42)
    assertEquals(dispatch, PlaybackDispatch.of(dispatch.data()))
    assertEquals(spotify, MediaNow.packageOf(dispatch.data()))
    assertNull(PlaybackDispatch.of("{\"media\":\"$spotify\"}"))
    assertNull(PlaybackDispatch.of(null))
  }

  @Test fun recoveryIsAtMostOneAndNeverOverPlaybackOrAnotherApp() {
    val dispatch = PlaybackDispatch(1, spotify, PlaybackMechanism.INTENT, true, "app", true, null, "", 0, false, 0)
    val paused = PlaybackReading(true, listOf(spotify(PlaybackStates.PAUSED)))
    assertNull(PlaybackRecoveryPolicy.next(dispatch, paused, 2_000, 2_000, false, true))
    assertEquals(PlaybackRecovery.SESSION, PlaybackRecoveryPolicy.next(dispatch, paused, 2_600, 2_000, false, true))
    assertNull(PlaybackRecoveryPolicy.next(dispatch, paused, 2_600, 1_000, false, true))
    assertNull(PlaybackRecoveryPolicy.next(dispatch, paused, 5_000, 4_000, true, true))
    for (state in listOf(PlaybackStates.PLAYING, PlaybackStates.BUFFERING, PlaybackStates.CONNECTING, PlaybackStates.ERROR)) {
      assertNull(PlaybackRecoveryPolicy.next(dispatch, PlaybackReading(true, listOf(spotify(state))), 5_000, 4_000, false, true))
    }
    val youtubeOnly = PlaybackReading(true, listOf(session(youtube, PlaybackStates.PAUSED)))
    assertNull(PlaybackRecoveryPolicy.next(dispatch, youtubeOnly, 5_000, 4_000, false, true))
    val viaSession = dispatch.copy(mechanism = PlaybackMechanism.SESSION)
    assertEquals(PlaybackRecovery.INTENT, PlaybackRecoveryPolicy.next(viaSession, paused, 2_600, 2_600, false, true))
    assertNull(PlaybackRecoveryPolicy.next(viaSession, paused, 2_600, 2_600, false, false))
  }

  @Test fun matchingIsAboutWhatWasAskedNotAnExactTitle() {
    fun match(command: PhoneCommand.MusicSearch, title: String?, artist: String?) =
      PlaybackMatcher.match(command, spotify(PlaybackStates.PLAYING, title, artist))
    // An artist asked, a song reported: the artist's name is enough.
    assertEquals(PlaybackMatcher.Match.MATCH, match(billordoArtist, "Cualquier canción", "Billordo"))
    assertEquals(PlaybackMatcher.Match.MATCH, match(PhoneCommand.MusicSearch("los Beatles"), "Let It Be - Remastered 2009", "The Beatles"))
    assertEquals(PhoneCommand.MusicSearch("Muchacha ojos de papel de Almendra").let { match(it, "Muchacha (Ojos de Papel)", "Almendra") },
      PlaybackMatcher.Match.MATCH)
    assertEquals(PlaybackMatcher.Match.MATCH, match(PhoneCommand.MusicSearch("Canción de Alicia en el país"), "Canción de Alicia en el País", "Serú Girán"))
    assertEquals(PlaybackMatcher.Match.PARTIAL, match(PhoneCommand.MusicSearch("Charly García Clics modernos"), "Clics modernos", "Otro"))
    assertEquals(PlaybackMatcher.Match.NONE, match(billordoArtist, "Persiana americana", "Soda Stereo"))
    assertEquals(PlaybackMatcher.Match.UNKNOWN, match(billordoArtist, null, null))
  }

  @Test fun aGenreOrAPlaylistCannotBeConfirmedFromATrackButIsNotCalledWrong() {
    val dispatch = PlaybackDispatch(1, spotify, PlaybackMechanism.INTENT, true, "app", true, null, "", 0, false, 0)
    val playing = PlaybackReading(true, listOf(spotify(PlaybackStates.PLAYING, "So What", "Miles Davis")))
    assertEquals(OutcomeVerdict.INDETERMINATE, PlaybackVerification.judge(PhoneCommand.MusicSearch("jazz", MediaApp.SPOTIFY), dispatch, playing).verdict)
    assertEquals(OutcomeVerdict.INDETERMINATE,
      PlaybackVerification.judge(PhoneCommand.MusicSearch("Domingo", MediaApp.SPOTIFY, MusicKind.PLAYLIST), dispatch, playing).verdict)
  }

  @Test fun theSameTrackAsBeforeMeansTheOrderWasNotTaken() {
    val before = spotify(PlaybackStates.PLAYING, "Persiana americana", "Soda Stereo")
    val dispatch = PlaybackDispatch(1, spotify, PlaybackMechanism.SESSION, true, "app", true, PlaybackStates.PLAYING, before.track, 1, true, 0)
    val observation = PlaybackVerification.judge(PhoneCommand.MusicSearch("jazz", MediaApp.SPOTIFY), dispatch, PlaybackReading(true, listOf(before)))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertEquals("Spotify siguió con «Persiana americana» de Soda Stereo; no cambió a jazz.", observation.detail)
  }

  @Test fun aChooserOrNoAppIsFollowedOnWhateverStartsPlaying() = runTest {
    val port = port()
    port.resolution = IntentResolution.Chooser
    val anyApp = PhoneCommand.MusicSearch("Billordo")
    port.onIntent = { later(1_000, this) { add(session("com.example.player", PlaybackStates.PLAYING, "Tema uno", "Billordo")) } }
    val (result, observation) = play(port, anyApp)
    assertNull(PlaybackDispatch.of(result.executionData)!!.target)
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertEquals("Reproduciendo «Tema uno» de Billordo en la app de música.", observation.detail)
  }

  @Test fun noAppCanPlayIsRefusedWithoutOpeningAnything() = runTest {
    val port = port()
    port.resolution = IntentResolution.None
    val (result, _) = play(port, PhoneCommand.MusicSearch("Billordo"))
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue(port.intents.isEmpty() && port.searches.isEmpty())
  }

  // The «media» reservation: a newer media order takes the place of a playback being checked; nothing else does.
  @Test fun aPendingPlaybackYieldsItsReservationToANewerMediaOrderOnly() {
    val gate = MediaPlaybackGate.begin()
    val playing = checkNotNull(ActionResources.acquire(billordo))
    try {
      assertTrue(playing.start(billordo))
      assertNull("a scene still waits", ActionResources.acquire(PhoneCommand.Scene("Cine")))
      checkNotNull(ActionResources.acquire(PhoneCommand.Media(MediaOp.STATUS)), { "a question does not need media" }).close()
      val pause = PhoneCommand.Media(MediaOp.PAUSE, spotify)
      val paused = checkNotNull(ActionResources.acquire(pause))
      assertFalse(MediaPlaybackGate.current(gate))
      // The yielded reservation closes late and must not release the pause's.
      playing.close()
      assertNull("the pause still holds media", ActionResources.acquire(PhoneCommand.Scene("Cine")))
      paused.close()
      assertNotNull(ActionResources.acquire(PhoneCommand.Scene("Cine")).also { it?.close() })
    } finally {
      playing.close()
    }
  }

  @Test fun aReservationNotStartedYetIsStillBusy() {
    val first = checkNotNull(ActionResources.acquire(billordo))
    try {
      assertNull(ActionResources.acquire(PhoneCommand.Media(MediaOp.PAUSE)))
    } finally {
      first.close()
    }
  }

  // 1.50.1: Spotify with the account. Simulated: the real Spotify is what the manual check on the phone proves.
  private val tema = SpotifyLink("spotify:track:t1", "Tema uno", "Billordo")

  @Test fun withTheAccountSpotifyGetsTheLinkOfWhatWasFoundAndItIsConfirmed() = runTest {
    val port = port()
    port.account = true
    port.answer = { delay(600); LinkLookup.Found(tema) }
    port.onLink = { later(2_000, this) { add(spotify(PlaybackStates.PLAYING, "Tema uno", "Billordo")) } }
    val (result, observation) = play(port)
    assertEquals("Le pedí a Spotify que reproduzca Billordo.", result.message)
    assertEquals(PhoneActionOutcome.HANDOFF, result.outcome)
    assertEquals(listOf("spotify:track:t1"), port.links)
    assertTrue("neither the intent nor the session", port.intents.isEmpty() && port.fromSearch.isEmpty())
    assertEquals(OutcomeVerdict.VERIFIED, observation.verdict)
    assertEquals("Reproduciendo «Tema uno» de Billordo en Spotify.", observation.detail)
    assertTrue(testScheduler.currentTime < 3_000)
  }

  @Test fun withTheAccountAndWithoutNotificationAccessTheOpenedTrackIsNamedButNotConfirmed() = runTest {
    val port = port()
    port.account = true
    port.access = false
    port.answer = { LinkLookup.Found(tema) }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.NOT_OBSERVABLE, observation.verdict)
    assertTrue(observation.detail, observation.detail.startsWith("Abrí «Tema uno» de Billordo en Spotify;"))
  }

  @Test fun nothingFoundShowsTheSearchAndIsNotASuccess() = runTest {
    val port = port()
    port.account = true
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertTrue(observation.detail, observation.detail.startsWith("No encontré Billordo en Spotify. Te abrí la búsqueda"))
    assertEquals(1, port.intents.size)
    assertTrue(port.links.isEmpty())
  }

  @Test fun anExpiredAccountSaysHowToReconnect() = runTest {
    val port = port()
    port.account = true
    port.answer = { LinkLookup.Expired }
    val (_, observation) = play(port)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, observation.verdict)
    assertTrue(observation.detail, "volvé a conectarla en Ajustes › Spotify" in observation.detail)
  }

  @Test fun aNewerOrderDuringTheLookupOpensNothing() = runTest {
    val port = port()
    port.account = true
    port.answer = { delay(1_000); LinkLookup.Found(tema) }
    backgroundScope.launch { delay(300); MediaPlaybackGate.supersede("orden pausa") }
    val (_, observation) = play(port)
    assertTrue(port.links.isEmpty() && port.intents.isEmpty())
    assertTrue(observation.detail, observation.detail.startsWith("Dejé de seguir"))
  }

  @Test fun youtubeNeverUsesTheSpotifyAccount() = runTest {
    val port = port()
    port.account = true
    port.resolution = IntentResolution.App(youtube)
    play(port, PhoneCommand.MusicSearch("Billordo", MediaApp.YOUTUBE))
    assertTrue(port.links.isEmpty())
    assertEquals(1, port.intents.size)
  }
}
