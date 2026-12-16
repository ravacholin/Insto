package com.example.phone

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.ServiceConnection
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.external.IRemoteCommandService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OmniremoteLocalProviderTest {
  private val remote = Remote()
  private val context = BindingContext(remote)
  private val binding = OmniremoteBinding()
  private val provider = OmniremoteLocalProvider(binding)
  private val adapter = OmniremoteAdapter(listOf(provider))

  @After fun releaseProviders() = offMain {
    binding.invalidate()
    InstinctDeviceCapabilities.omniremoteProvider.invalidate()
  }

  @Test fun healthCatalogDoesNotExecuteAndADeviceFailureLeavesProviderHealthy() = offMain {
    shadowOf(context.packageManager).installPackage(PackageInfo().apply {
      packageName = OmniremoteBinding.PACKAGE
    })
    val discovered = mutableMapOf<String, HealthCheck>()
    val health = OmniremoteHealth(context, provider) { discovered[it.id] = it }
    kotlinx.coroutines.runBlocking {
      val catalog = health.checks().single { it.id == "omniremote.catalog" }
      val device = OmniremoteHealth.deviceId(TV)
      assertEquals(HealthCode.VERIFIED, catalog.probe().code)
      assertEquals(HealthCode.PREFLIGHT, discovered.getValue(device).probe().code)
      assertTrue(remote.requests.isEmpty())
      val read = discovered.getValue("$device.read")
      assertEquals(HealthEffect.RESOURCE, read.effect)
      remote.stateFailure = "DEVICE_UNREACHABLE"
      assertEquals(HealthCode.DEVICE_UNREACHABLE, read.probe().code)
      assertEquals(HealthCode.VERIFIED, catalog.probe().code)
      assertEquals(listOf("GET_STATE"), remote.requests.map { it.command })
    }
  }

  @Test fun bindsExplicitlyNegotiatesV1AndReusesUntilInvalidated() = offMain {
    remote.version = 2
    assertEquals(listOf(TV), adapter.targets(context, power))
    assertEquals("com.aistudio.omnitvremote.qvrtm.BIND_EXTERNAL_CONTROL", context.intent?.action)
    assertEquals(ComponentName("com.aistudio.omnitvremote.qvrtm", "com.example.external.RemoteCommandService"),
      context.intent?.component)
    assertEquals(Context.BIND_AUTO_CREATE, context.flags)
    assertEquals(1, remote.versionCalls)
    assertEquals(listOf(0L), remote.cursors)
    assertEquals(0, context.unbinds)
    assertEquals(listOf(TV), adapter.targets(context, power))
    assertEquals(1, context.binds)

    remote.version = 0
    assertTrue(adapter.blocker(context, power, null)!!.reason.contains("versión"))
    assertEquals(listOf(0L), remote.cursors)
    binding.invalidate()
    assertEquals(context.binds, context.unbinds)
  }

  @Test fun productionRegistryDiscoversAndExecutesThroughTheLocalProvider() = offMain {
    val discovered = InstinctDeviceCapabilities.discover(context, mute)
    assertNull(discovered.blocker)
    assertEquals(listOf(TV), discovered.targets)

    val command = InstinctCapabilities.command(mute.id, params("muted", true)) as PhoneCommand.Platform
    val result = InstinctDeviceCapabilities.execute(context, command, "registry-execution", foreground = false)
    assertTrue(result.message, result.verifiedLocally)
    assertEquals(listOf("SET_MUTE", "GET_STATE"), remote.requests.map { it.command })
    assertEquals(1, context.binds)
  }

  @Test fun deniedCallerNeverDiscoversOrExecutes() = offMain {
    remote.authorized = false
    assertTrue(adapter.blocker(context, power, null)!!.reason.contains("autoriza a Insto"))
    assertTrue(remote.cursors.isEmpty())
    assertTrue(remote.requests.isEmpty())
    assertEquals(context.binds, context.unbinds)
  }

  @Test fun releasesTheConnectionWhenAndroidRejectsTheBind() = offMain {
    context.bindAllowed = false
    assertTrue(adapter.blocker(context, power, null)!!.reason.contains("servicio local"))
    assertEquals(0, remote.versionCalls)
    assertEquals(1, context.unbinds)
  }

  /** 2026-12 audit: a slow cold connection no longer eats the first order's time («the second one works»). */
  @Test fun aSlowColdConnectionLeavesTheFirstOrderItsWholeBudget() = offMain {
    // The handshake of a cold start takes longer than one call's budget, but less than the connection's.
    remote.versionDelayMillis = 450
    val cold = OmniremoteBinding(callTimeoutMillis = 400)
    try {
      val deadline = android.os.SystemClock.elapsedRealtime() + 5_000L
      val answer = cold.open(context).use { session -> session.call(deadline) { 7 } }
      assertEquals(7, answer)
      assertEquals(1, context.binds)
    } finally {
      cold.invalidate()
    }
  }

  @Test fun timesOutWaitingForServiceAndUnbinds() = offMain {
    context.connect = false
    val timedAdapter = OmniremoteAdapter(listOf(OmniremoteLocalProvider(OmniremoteBinding(callTimeoutMillis = 50))))
    assertTrue(timedAdapter.blocker(context, power, null)!!.reason.contains("temporalmente"))
    assertEquals(1, context.binds)
    assertEquals(1, context.unbinds)
  }

  @Test fun paginatesWithoutLosingIdPrecisionAndOffersSupportedControls() = offMain {
    remote.pages = mapOf(0L to (listOf(ID) to ID), ID to (listOf(ID + 1, ID + 2) to null))
    remote.device = { id -> when (id) {
      ID -> device(id, "ANDROID_TV", listOf("POWER_ON", "POWER_OFF", "SET_VOLUME", "SET_MUTE"),
        listOf("power", "volume", "muted"))
      ID + 1 -> device(id, "SAMSUNG_TIZEN", listOf("POWER_ON", "POWER_OFF"), emptyList())
      else -> device(id, "MACOS", listOf("SET_VOLUME", "SET_MUTE"), listOf("volume", "muted"))
    } }
    assertEquals(listOf(TV, "omniremote:${ID + 1}"), adapter.targets(context, power))
    assertEquals(listOf(TV, "omniremote:${ID + 2}"), adapter.targets(context, volume))
    assertEquals(listOf(TV, "omniremote:${ID + 2}"), adapter.targets(context, mute))
    assertEquals(listOf(0L, ID), remote.cursors)
    assertEquals(3, remote.details.size)
    assertTrue(remote.details.contains(ID + 1))
  }

  @Test fun mapsCommandsAndVerifiesUsingFreshState() = offMain {
    val inputs = listOf(
      Triple(power, params("on", true), "POWER_ON" to "{}"),
      Triple(power, params("on", false), "POWER_OFF" to "{}"),
      Triple(volume, params("percent", 100), "SET_VOLUME" to """{"level":100}"""),
      Triple(mute, params("muted", false), "SET_MUTE" to """{"muted":false}"""),
    )
    for ((index, input) in inputs.withIndex()) {
      val (spec, arguments, expected) = input
      val result = adapter.execute(context, spec, arguments, "operation:$index")
      assertTrue(result.message, result.verifiedLocally)
      val request = remote.requests.last { it.command != "GET_STATE" }
      assertEquals(expected, request.command to request.arguments)
      assertEquals(ID, request.deviceId)
      assertTrue(request.executionId.matches(Regex("[A-Za-z0-9_-]{12,64}")))
      val read = remote.requests.last()
      assertEquals("GET_STATE", read.command)
      assertEquals("{}", read.arguments)
      assertFalse(request.executionId == read.executionId)
    }
    assertEquals(remote.requests.size, remote.requests.map { it.executionId }.toSet().size)
    assertEquals(1, context.binds)
    assertEquals(listOf(ID), remote.details)
  }

  @Test fun instoRoutesNamesRoomsAndSavedAliasesToTheRightDevice() = offMain {
    val living = ID + 1
    val pc = ID + 2
    remote.pages = mapOf(0L to (listOf(ID, living, pc) to null))
    remote.device = { id -> when (id) {
      ID -> defaultDevice(id).put("name", "TV Android").put("room", "Cuarto")
      living -> device(id, "SAMSUNG_TIZEN", listOf("POWER_ON", "POWER_OFF"), emptyList()).put("room", "Living")
      else -> device(id, "MACOS", listOf("GET_STATE", "SET_VOLUME", "SET_MUTE"), listOf("volume", "muted"))
        .put("name", "MacBook").put("room", "Escritorio")
    } }
    OmniremoteAliases(context).save("omniremote:$pc", "PC, Computadóra")
    val expected = listOf(
      "Encender cuarto" to Triple(ID, "POWER_ON", "{}"),
      "Apagá el cuarto" to Triple(ID, "POWER_OFF", "{}"),
      "Encendé el televisor del living" to Triple(living, "POWER_ON", "{}"),
      "Apagar living" to Triple(living, "POWER_OFF", "{}"),
      "subi volumen pc al 100" to Triple(pc, "SET_VOLUME", """{"level":100}"""),
      "Mutear computadora" to Triple(pc, "SET_MUTE", """{"muted":true}"""),
      "Silenciar PC" to Triple(pc, "SET_MUTE", """{"muted":true}"""),
      "Desmuteá la PC" to Triple(pc, "SET_MUTE", """{"muted":false}"""),
    )
    for ((index, entry) in expected.withIndex()) {
      val (text, request) = entry
      assertFalse(text, PhoneCommandParser().parse(text) is PhoneRoute.Local)
      val order = requireNotNull(OmniremoteCommands.parse(text)) { text }
      val route = OmniremoteCommands.resolve(context, order) as PhoneRoute.Local
      assertEquals(SemanticCommandGuard.Verdict.Accepted, SemanticCommandGuard.check(text, listOf(route.command), java.util.Calendar.getInstance()))
      val result = PhoneActionExecutor(context).execute(route.command, executionId = "insto-test:$index", foreground = true)
      assertEquals(text, living != request.first, result.verifiedLocally)
      val dispatched = remote.requests.last { it.command != "GET_STATE" }
      assertEquals(text, request, Triple(dispatched.deviceId, dispatched.command, dispatched.arguments))
    }
  }

  @Test fun directOrdersUseSavedAliasesAndTheSamsungMuteKey() = offMain {
    val samsung = ID + 1
    val other = ID + 2
    remote.pages = mapOf(0L to (listOf(ID, samsung, other) to null))
    remote.device = { id ->
      val entry = when (id) {
        ID -> defaultDevice(id).put("name", "FlowBox-Z3")
        samsung -> device(id, "SAMSUNG_TIZEN", listOf("GET_STATE", "POWER_ON", "POWER_OFF", "KEY"),
          listOf("controlReachable")).put("name", "[TV] Samsung 7 Series (50)").put("keys", JSONArray(listOf("MUTE")))
        else -> defaultDevice(id).put("name", "Otro televisor")
      }
      entry.put("room", "Living Room")
    }
    val aliases = OmniremoteAliases(context)
    aliases.save("omniremote:$samsung", "Living, Samsung")
    aliases.save(TV, "Cuarto")

    val expected = listOf(
      "Encender living" to Triple(samsung, "POWER_ON", "{}"),
      "Apagar cuarto" to Triple(ID, "POWER_OFF", "{}"),
      "Mutear Samsung" to Triple(samsung, "KEY", """{"key":"MUTE"}"""),
    )
    for ((index, entry) in expected.withIndex()) {
      val (text, request) = entry
      val order = requireNotNull(OmniremoteCommands.parse(text))
      val route = OmniremoteCommands.resolve(context, order)
      assertTrue("$text: $route", route is PhoneRoute.Local)
      val command = (route as PhoneRoute.Local).command
      val result = PhoneActionExecutor(context).execute(command, executionId = "alias-test:$index", foreground = true)
      assertEquals(text, request.first == ID, result.verifiedLocally)
      val dispatched = remote.requests.last { it.command != "GET_STATE" }
      assertEquals(text, request, Triple(dispatched.deviceId, dispatched.command, dispatched.arguments))
    }
    assertEquals(listOf("POWER_ON", "POWER_OFF", "GET_STATE", "KEY"), remote.requests.map { it.command })

    val unmute = requireNotNull(OmniremoteCommands.parse("Desmutear Samsung"))
    assertTrue(OmniremoteCommands.resolve(context, unmute) is PhoneRoute.Unsupported)
    val absolute = InstinctCapabilities.command(mute.id, params("muted", true).put("device", "omniremote:$samsung")) as PhoneCommand.Platform
    val unattended = InstinctDeviceCapabilities.execute(context, absolute, "absolute-mute", foreground = false)
    assertEquals(PhoneActionOutcome.REJECTED, unattended.outcome)
    assertEquals(1, remote.requests.count { it.command == "KEY" })
  }

  @Test fun directSamsungMuteUsesBinderWhenTheCatalogueDoesNotListTheMuteKey() = offMain {
    remote.device = { id ->
      device(id, "SAMSUNG_TIZEN", listOf("GET_STATE", "KEY"), listOf("controlReachable"))
        .put("keys", JSONArray(listOf("VOL_UP"))).put("name", "Samsung")
    }
    OmniremoteAliases(context).save(TV, "Living")
    val order = requireNotNull(OmniremoteCommands.parse("Mutear living"))
    val route = OmniremoteCommands.resolve(context, order)
    assertTrue(route.toString(), route is PhoneRoute.Local)
    val result = PhoneActionExecutor(context).execute((route as PhoneRoute.Local).command,
      executionId = "samsung-mute-incomplete-catalogue", foreground = true)
    assertEquals(PhoneActionOutcome.UNCERTAIN, result.outcome)
    val request = remote.requests.single()
    assertEquals(ID, request.deviceId)
    assertEquals("KEY", request.command)
    assertEquals("MUTE", JSONObject(request.arguments).getString("key"))
  }

  @Test fun ambiguousRoomsRequireAUniqueAliasAndNeverDispatch() = offMain {
    remote.pages = mapOf(0L to (listOf(ID, ID + 1) to null))
    remote.device = { id -> defaultDevice(id).put("name", "TV $id").put("room", "Living") }
    val order = requireNotNull(OmniremoteCommands.parse("apagá living"))
    assertTrue(OmniremoteCommands.resolve(context, order) is PhoneRoute.Unsupported)
    assertTrue(remote.requests.isEmpty())

    OmniremoteAliases(context).save(TV, "principal, pantalla")
    val named = requireNotNull(OmniremoteCommands.parse("apagá principal"))
    val route = OmniremoteCommands.resolve(context, named) as PhoneRoute.Local
    assertEquals(TV, InstinctCapabilities.platform(route.command as PhoneCommand.Platform).second.getString("device"))
  }

  @Test fun wakesARegisteredDeviceWithoutFirstOpeningItsControlChannel() = offMain {
    remote.stateFailure = "DEVICE_AUTHORIZATION_REQUIRED"
    val result = adapter.execute(context, power, params("on", true), "wake-sleeping")
    assertEquals(PhoneActionOutcome.UNCERTAIN, result.outcome)
    assertTrue(result.message.contains("enviada"))
    assertEquals(listOf("POWER_ON", "GET_STATE"), remote.requests.map { it.command })
  }

  @Test fun trustsAConfirmedPowerOffWhenTheTvCanNoLongerBeReached() = offMain {
    remote.stateFailure = "DEVICE_UNREACHABLE"
    remote.replyToWrite = { id -> reply(data = JSONObject().put("power", false), id = id) }
    val result = adapter.execute(context, power, params("on", false), "verified-off")
    assertTrue(result.message, result.verifiedLocally)
    assertEquals(listOf("POWER_OFF"), remote.requests.map { it.command })
  }

  @Test fun rejectsUnauthorizedTvAndDistinguishesUnreachableTv() = offMain {
    remote.failure = "DEVICE_AUTHORIZATION_REQUIRED"
    val denied = adapter.execute(context, power, params("on", false), "denied")
    assertEquals(PhoneActionOutcome.REJECTED, denied.outcome)
    assertTrue(denied.message.contains("autorizá", ignoreCase = true))
    assertEquals(listOf("POWER_OFF"), remote.requests.map { it.command })

    val deniedVolume = adapter.execute(context, volume, params("percent", 75), "denied-volume")
    assertEquals(PhoneActionOutcome.REJECTED, deniedVolume.outcome)
    assertTrue(deniedVolume.message.contains("autorizá", ignoreCase = true))

    remote.failure = "DEVICE_UNREACHABLE"
    val unreachable = adapter.execute(context, volume, params("percent", 75), "unreachable")
    assertEquals(PhoneActionOutcome.REJECTED, unreachable.outcome)
    assertTrue(unreachable.message.contains("temporalmente"))
    assertEquals(HealthCode.DEVICE_UNREACHABLE.name, unreachable.healthCode)
    assertFalse(unreachable.verifiedLocally)
    assertEquals("SET_VOLUME", remote.requests.last().command)
  }

  @Test fun missingOrDifferentStateIsUncertain() = offMain {
    remote.device = { device(it, "SAMSUNG_TIZEN", listOf("POWER_ON", "POWER_OFF"), emptyList()) }
    assertEquals(PhoneActionOutcome.UNCERTAIN, adapter.execute(context, power, params("on", false), "no-field").outcome)
    assertEquals(listOf("POWER_OFF"), remote.requests.map { it.command })

    remote.device = { defaultDevice(it) }
    remote.applyWrites = false
    val result = adapter.execute(context, volume, params("percent", 80), "mismatch")
    assertEquals(PhoneActionOutcome.UNCERTAIN, result.outcome)
    assertFalse(result.verifiedLocally)
  }

  @Test fun verifiesThePhysicalVolumeStepOnExecutionAndRecovery() = offMain {
    remote.applyWrites = false
    remote.reportVolume(percent = 33, level = 5, max = 15)
    val request = params("percent", 32)

    assertTrue(adapter.execute(context, volume, request, "rounded-volume").verifiedLocally)
    assertTrue(adapter.observe(context, volume, request, "rounded-volume")!!.verifiedLocally)

    remote.reportVolume(percent = 40, level = 6, max = 15)
    assertNull(adapter.observe(context, volume, request, "rounded-volume"))
    assertEquals(PhoneActionOutcome.UNCERTAIN,
      adapter.execute(context, volume, request, "different-volume").outcome)
  }

  @Test fun reconnectsAndRecoversTheSameIdWithoutExecutingAgain() = offMain {
    remote.disconnectOnWrite = { context.disconnect() }
    val result = adapter.execute(context, mute, params("muted", true), "stable-journal-id")
    assertTrue(result.message, result.verifiedLocally)
    val request = remote.requests.single { it.command == "SET_MUTE" }
    assertEquals(listOf(request.executionId), remote.lookups)
    assertTrue(remote.versionCalls >= 2)
    assertNull(adapter.observe(context, mute, params("muted", true), "another-journal-id"))
    assertTrue(adapter.observe(context, mute, params("muted", true), "stable-journal-id")!!.verifiedLocally)
    assertEquals(request.executionId, remote.lookups.last())
    assertEquals(1, remote.requests.count { it.command == "SET_MUTE" })
    assertEquals(2, context.binds)
    // The lost connection is released on the thread that saw the disconnection, possibly after the reconnection.
    assertTrue(context.released.await(5, TimeUnit.SECONDS))
    assertEquals(1, context.unbinds)
  }

  @Test fun pollsPendingAndRecoversAfterBinderCallTimeout() = offMain {
    val release = CountDownLatch(1)
    val timedBinding = OmniremoteBinding(callTimeoutMillis = 500)
    try {
      remote.replyToWrite = { id ->
        if (remote.requests.last().command == "SET_MUTE") {
          reply("PENDING", "ACCEPTED", id = id)
        } else {
          check(release.await(5, TimeUnit.SECONDS))
          reply("SENT", "DISPATCHED", id = id)
        }
      }
      val timedAdapter = OmniremoteAdapter(listOf(OmniremoteLocalProvider(timedBinding)))
      assertTrue(timedAdapter.execute(context, mute, params("muted", true), "pending-mute").verifiedLocally)
      assertTrue(timedAdapter.execute(context, volume, params("percent", 74), "timed-volume").verifiedLocally)
      val writes = remote.requests.filter { it.command != "GET_STATE" }
      assertEquals(listOf("SET_MUTE", "SET_VOLUME"), writes.map { it.command })
      assertEquals(writes.map { it.executionId }, remote.lookups)
      assertEquals(1, context.binds)
    } finally {
      release.countDown()
      timedBinding.invalidate()
    }
  }

  @Test fun losingTheLedgerAfterAdmissionLeavesTheResultUncertain() = offMain {
    remote.applyWrites = false
    remote.replyToWrite = { id ->
      remote.forget(id)
      reply("PENDING", "ACCEPTED", id = id)
    }
    val result = adapter.execute(context, mute, params("muted", true), "pending-mute")
    assertEquals(PhoneActionOutcome.UNCERTAIN, result.outcome)
    val write = remote.requests.single { it.command == "SET_MUTE" }
    assertEquals(listOf(write.executionId), remote.lookups)
  }

  @Test fun losingAuthorizationAfterAdmissionLeavesTheResultUncertain() = offMain {
    remote.replyToWrite = { id ->
      remote.authorized = false
      reply("PENDING", "ACCEPTED", id = id)
    }
    val result = adapter.execute(context, mute, params("muted", true), "pending-mute")
    assertEquals(PhoneActionOutcome.UNCERTAIN, result.outcome)
    assertTrue(result.message.contains("autoriza a Insto"))
    assertEquals(listOf("SET_MUTE"), remote.requests.map { it.command })
  }

  @Test fun refreshedCatalogReportsOnlyTargetsWithChangedControls() = offMain {
    val catalog = OmniremoteCatalog { 0L }
    val before = OmniremoteAdapter.Device(TV, setOf(OmniremoteAdapter.Control.POWER), "Tele")
    val other = OmniremoteAdapter.Device("omniremote:${ID + 1}", setOf(OmniremoteAdapter.Control.VOLUME))
    val changes = mutableListOf<Pair<Set<String>, Boolean>>()
    val deadline = android.os.SystemClock.elapsedRealtime() + 2_000L
    fun current(devices: List<OmniremoteAdapter.Device>) = catalog.all(
      context, deadline, refresh = true, authorize = {}, onTargetsChanged = { ids, loss -> changes += ids to loss },
    ) { devices }

    current(listOf(before, other))
    current(listOf(before.copy(name = "Otra etiqueta"), other))
    assertTrue(changes.isEmpty())
    current(listOf(before.copy(controls = emptySet()), other))
    assertEquals(listOf(setOf(TV) to true), changes)
  }

  @Test fun lateEvidenceCannotOverwriteANewerAuthorizationOrConnection() = offMain {
    var generation = 1L
    val catalog = OmniremoteCatalog { generation }
    fun observe(g: Long, sequence: Long, code: HealthCode) {
      catalog.observed(context, OmniremoteBinding.Observation(g, sequence), code, 1) {}
    }
    observe(1, 2, HealthCode.PROVIDER_UNTRUSTED)
    observe(1, 1, HealthCode.VERIFIED)
    assertEquals(HealthCode.PROVIDER_UNTRUSTED, catalog.recent(context)?.code)
    generation++
    observe(2, 4, HealthCode.VERIFIED)
    observe(2, 3, HealthCode.PROVIDER_DOWN)
    observe(1, 5, HealthCode.PROVIDER_UNTRUSTED)
    assertEquals(HealthCode.VERIFIED, catalog.recent(context)?.code)
  }

  @Test fun cachedMetadataDoesNotAuthorizeADispatchOrDiscovery() = offMain {
    assertEquals(listOf(TV), adapter.targets(context, mute))
    remote.authorized = false
    val result = adapter.execute(context, mute, params("muted", true), "revoked-authorization")
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertEquals(HealthCode.PROVIDER_UNTRUSTED.name, result.healthCode)
    assertTrue(adapter.targets(context, mute).isEmpty())
    assertTrue(remote.requests.isEmpty())
  }

  @Test fun manualRefreshDetectsChangedMetadataAndDeathForcesDiscovery() = offMain {
    provider.devices(context)
    remote.device = { id -> defaultDevice(id).put("name", "Nueva tele") }
    assertEquals("", provider.devices(context).single().name)
    assertEquals("Nueva tele", provider.discover(context, refresh = true).single().name)
    context.disconnect()
    assertEquals("Nueva tele", provider.devices(context).single().name)
    assertEquals(2, context.binds)
    assertEquals(3, remote.cursors.size)
  }

  @Test fun concurrentDiscoveryUsesOneProviderQuery() = offMain {
    val executor = Executors.newFixedThreadPool(2)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    try {
      remote.device = { id ->
        entered.countDown()
        check(release.await(5, TimeUnit.SECONDS))
        defaultDevice(id)
      }
      val first = executor.submit<List<OmniremoteAdapter.Device>> { provider.devices(context) }
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      val second = executor.submit<List<OmniremoteAdapter.Device>> { provider.devices(context) }
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
      while (provider.metrics()["shared_reads"] == 0L && System.nanoTime() < deadline) Thread.yield()
      release.countDown()
      assertEquals(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS))
      assertEquals(1, context.binds)
      assertEquals(listOf(0L), remote.cursors)
      assertEquals(listOf(ID), remote.details)
      assertEquals(1L, provider.metrics()["shared_reads"])
    } finally {
      release.countDown()
      executor.shutdownNow()
    }
  }

  @Test fun idleConnectionIsReleasedWithoutFurtherWork() = offMain {
    val shortBinding = OmniremoteBinding(idleMillis = 30)
    OmniremoteLocalProvider(shortBinding).devices(context)
    assertTrue(context.released.await(5, TimeUnit.SECONDS))
    assertEquals(1, context.unbinds)
  }

  @Test fun blockedTransactionsAreBoundedAndReceiptsCanStillBeRead() = offMain {
    val executor = Executors.newFixedThreadPool(6)
    val entered = CountDownLatch(6)
    val release = CountDownLatch(1)
    val timed = OmniremoteBinding(callTimeoutMillis = 500)
    fun deadline() = android.os.SystemClock.elapsedRealtime() + 2_000L
    try {
      timed.open(context).use { assertEquals(1, it.call(deadline()) { api -> api.apiVersion }) }
      val blocked = List(6) {
        executor.submit<HealthCode?> {
          timed.open(context).use { session ->
            try {
              session.call(deadline()) { entered.countDown(); release.await() }
              null
            } catch (error: OmniremoteBinding.Unavailable) {
              error.health
            }
          }
        }
      }
      assertTrue(entered.await(3, TimeUnit.SECONDS))
      blocked.forEach { assertEquals(HealthCode.TIMEOUT, it.get(3, TimeUnit.SECONDS)) }
      val refused = runCatching { timed.open(context).use { it.call(deadline()) { api -> api.apiVersion } } }
      assertEquals(HealthCode.RATE_LIMIT, (refused.exceptionOrNull() as OmniremoteBinding.Unavailable).health)
      assertEquals(1, timed.open(context).use { it.call(deadline(), receipt = true) { api -> api.apiVersion } })
      assertEquals(1, context.binds)
    } finally {
      release.countDown()
      executor.shutdownNow()
      timed.invalidate()
    }
  }

  @Test fun independentDevicesCanDispatchConcurrently() = offMain {
    val secondId = ID + 1
    val firstEntered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(2)
    remote.applyWrites = false
    remote.replyToWrite = { id ->
      if (remote.requests.first { it.executionId == id }.deviceId == ID) {
        firstEntered.countDown()
        check(release.await(5, TimeUnit.SECONDS))
      }
      reply(data = JSONObject().put("power", false), id = id)
    }
    try {
      val a = executor.submit<PhoneActionResult> { adapter.execute(context, power, params("on", false), "parallel-first") }
      assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
      val b = executor.submit<PhoneActionResult> {
        adapter.execute(context, power, params("on", false).put("device", "omniremote:$secondId"), "parallel-second")
      }
      assertTrue(b.get(3, TimeUnit.SECONDS).verifiedLocally)
      assertFalse(a.isDone)
      release.countDown()
      assertTrue(a.get(3, TimeUnit.SECONDS).verifiedLocally)
      assertEquals(1, context.binds)
    } finally {
      release.countDown()
      executor.shutdownNow()
    }
  }

  @Test fun staleVoiceRequestCannotDispatchAfterMetadataValidation() = offMain {
    var validationDone = false
    remote.device = { id -> defaultDevice(id).also { validationDone = true } }
    val result = adapter.executeAuthorized(context, power, params("on", true), "cancel-after-metadata") { !validationDone }
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue(remote.requests.isEmpty())
  }

  @Test fun measuresRepeatedVoiceDispatchWithTheSameProviderFixture() = offMain {
    remote.device = { id -> defaultDevice(id).put("name", "Tele").put("room", "Living") }
    val times = List(12) { index ->
      val started = System.nanoTime()
      val route = OmniremoteCommands.resolve(context, requireNotNull(OmniremoteCommands.parse("apagá living"))) as PhoneRoute.Local
      val command = route.command as PhoneCommand.Platform
      assertTrue(InstinctDeviceCapabilities.execute(context, command, "perf-$index", foreground = true).verifiedLocally)
      TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - started)
    }.sorted()
    val queries = remote.cursors.size + remote.details.size
    val transactions = remote.versionCalls + queries + remote.requests.size + remote.lookups.size
    println("OMNIREMOTE_PERF orders=12 binds=${context.binds} queries=$queries transactions=$transactions p50_us=${times[5]} p95_us=${times[11]}")
  }

  // ---- Mac control (docs/OMNIREMOTE-MAC.md) ----

  private fun useMac() {
    remote.device = ::macDevice
    remote.macIds = setOf(ID)
  }

  private fun route(text: String, shared: String? = null, local: Boolean = false) =
    OmniremoteCommands.resolve(context, requireNotNull(OmniremoteCommands.parse(text)) { text }, shared, local)

  private fun run(text: String, id: String, shared: String? = null): PhoneActionResult {
    val command = (route(text, shared) as PhoneRoute.Local).command as PhoneCommand.Platform
    return InstinctDeviceCapabilities.execute(context, command, id, foreground = true)
  }

  private fun keys() = remote.requests.filter { it.command == "MAC_MEDIA_KEY" }

  @Test fun macMediaPausesTheSourceThatPlaysAndNeverAppleMusic() = offMain {
    useMac()
    remote.mac.source("app:com.apple.Music:1", "MUSIC", "PLAYING")
    remote.mac.source("app:com.spotify.client:2", "SPOTIFY", "PAUSED")
    remote.mac.source("chrome:1:7", "SPOTIFY_WEB", "PLAYING")
    val paused = run("Pausá Spotify en la iMac", "mac-pause")
    assertTrue(paused.message, paused.verifiedLocally)
    assertEquals("""{"sourceId":"chrome:1:7","key":"PAUSE"}""", keys().single().arguments)
    // Without a player: the only compatible source that plays now is none, Apple Music is never a candidate.
    val generic = run("Pausá la música en la iMac", "mac-generic")
    assertEquals(PhoneActionOutcome.NEEDS_INPUT, generic.outcome)
    assertEquals(1, keys().size)
    assertTrue(remote.requests.none { "com.apple.Music" in it.arguments })
    // The list answer never names it either.
    val listed = run("¿Qué reproductores están abiertos en la iMac?", "mac-list")
    assertTrue(listed.message, listed.verifiedLocally && "Spotify (app)" in listed.message && "Música" !in listed.message)
    // Apple Music asked by name is refused before anything is sent.
    val before = remote.requests.size
    assertTrue(route("Reanudá Apple Music en la iMac") is PhoneRoute.Unsupported)
    assertEquals(before, remote.requests.size)
  }

  @Test fun macSpotifyAppAndWebOpenTogetherAskInsteadOfGuessing() = offMain {
    useMac()
    remote.mac.source("app:com.spotify.client:2", "SPOTIFY", "PLAYING")
    remote.mac.source("chrome:1:7", "SPOTIFY_WEB", "PLAYING")
    val asked = run("Pausá Spotify en la iMac", "mac-ambiguous")
    assertEquals(PhoneActionOutcome.NEEDS_INPUT, asked.outcome)
    assertTrue(keys().isEmpty())
    assertTrue(run("Pausá la app de Spotify en la iMac", "mac-app").verifiedLocally)
    assertTrue(run("Pausá Spotify web en la iMac", "mac-web").verifiedLocally)
    assertEquals(listOf("app:com.spotify.client:2", "chrome:1:7"), keys().map { JSONObject(it.arguments).getString("sourceId") })
  }

  @Test fun macRestartedSourceIsRediscoveredOnceAndARepeatNeverSendsASecondKey() = offMain {
    useMac()
    remote.mac.source("chrome:1:7", "YOUTUBE", "PLAYING")
    remote.mac.once["MAC_MEDIA_KEY"] = {
      // Chrome restarted between the list and the key: the tab has a new ephemeral ID.
      remote.mac.sources.clear()
      remote.mac.source("chrome:2:9", "YOUTUBE", "PLAYING")
      reply("REJECTED", "SOURCE_CHANGED")
    }
    val result = run("Pausá YouTube en la iMac", "mac-restart")
    assertTrue(result.message, result.verifiedLocally)
    assertEquals(2, remote.requests.count { it.command == "MAC_MEDIA_LIST" })
    assertEquals(listOf("chrome:1:7", "chrome:2:9"), keys().map { JSONObject(it.arguments).getString("sourceId") })
    assertEquals(2, keys().map { it.executionId }.distinct().size)
    // The same execution again (a recovered journal entry): its receipt answers, no list and no key are sent.
    val requests = remote.requests.size
    val again = run("Pausá YouTube en la iMac", "mac-restart")
    assertTrue(again.message, again.verifiedLocally)
    assertTrue(remote.requests.drop(requests).none { it.command == "MAC_MEDIA_KEY" || it.command == "MAC_MEDIA_LIST" })
    // A closed source: nothing to control, nothing sent.
    remote.mac.sources.clear()
    val closed = run("Pausá YouTube en la iMac", "mac-closed")
    assertEquals(PhoneActionOutcome.REJECTED, closed.outcome)
    assertEquals(2, keys().size)
  }

  @Test fun macLostConnectionRecoversByTheOriginalIdAndAnUnknownResultStaysUncertain() = offMain {
    useMac()
    remote.mac.source("app:com.spotify.client:2", "SPOTIFY", "PAUSED")
    remote.disconnectOnWrite = { if (remote.requests.last().command == "MAC_MEDIA_KEY") context.disconnect() }
    val resumed = run("Reanudá Spotify en la iMac", "mac-lost")
    assertTrue(resumed.message, resumed.verifiedLocally)
    val key = keys().single()
    assertTrue(key.executionId in remote.lookups)
    val command = (route("Reanudá Spotify en la iMac") as PhoneRoute.Local).command as PhoneCommand.Platform
    assertTrue(InstinctDeviceCapabilities.observe(context, command, "mac-lost")!!.verifiedLocally)
    assertNull(InstinctDeviceCapabilities.observe(context, command, "mac-other"))
    assertEquals(1, keys().size)

    // The receipt is lost after admission: uncertain, and no second key.
    remote.disconnectOnWrite = null
    remote.replyToWrite = { id ->
      if (remote.requests.last().command == "MAC_MEDIA_KEY") { remote.forget(id); reply("PENDING", "ACCEPTED", id = id) }
      else null
    }
    val unknown = run("Pausá Spotify en la iMac", "mac-unknown")
    assertEquals(PhoneActionOutcome.UNCERTAIN, unknown.outcome)
    assertEquals(2, keys().size)
  }

  @Test fun macVolumeStepsQueriesAndNoReadIsNeverZero() = offMain {
    useMac()
    val down = run("Bajá diez puntos el volumen de la iMac", "mac-points")
    assertTrue(down.message, down.verifiedLocally && "22 %" in down.message)
    assertEquals("""{"level":22}""", remote.requests.single { it.command == "SET_VOLUME" }.arguments)
    val up = run("Subí un poco el volumen de la iMac", "mac-step")
    assertTrue(up.message, up.verifiedLocally && "28 %" in up.message)
    assertEquals("""{"key":"VOL_UP"}""", remote.requests.last { it.command == "KEY" }.arguments)
    assertTrue(run("¿A qué volumen está la iMac?", "q1").message.contains("28 %"))
    assertTrue(run("¿Está muteada la iMac?", "q2").message.startsWith("No"))
    assertTrue(run("¿Está accesible la iMac?", "q3").verifiedLocally)

    remote.stateFailure = "DEVICE_UNREACHABLE"
    val writes = remote.requests.count { it.command == "SET_VOLUME" }
    val blind = run("Subí 10 puntos el volumen de la iMac", "mac-blind")
    assertEquals(PhoneActionOutcome.REJECTED, blind.outcome)
    assertEquals(writes, remote.requests.count { it.command == "SET_VOLUME" })
    val volume = run("¿A qué volumen está la iMac?", "q4")
    assertEquals(PhoneActionOutcome.UNCERTAIN, volume.outcome)
    assertFalse(volume.message, "0 %" in volume.message)
    val reachable = run("¿Está accesible la iMac?", "q5")
    assertFalse(reachable.verifiedLocally)
    assertTrue(reachable.message, "no confirma un apagado" in reachable.message)
  }

  @Test fun macLinksAndDisplaySleepAreDeliveriesNotConfirmations() = offMain {
    useMac()
    val opened = run("Abrí este video en la iMac", "mac-link", shared = "Mirá esto https://www.youtube.com/watch?v=abc")
    assertEquals(PhoneActionOutcome.HANDOFF, opened.outcome)
    assertTrue(opened.message, "no confirma" in opened.message)
    assertEquals("""{"url":"https:\/\/www.youtube.com\/watch?v=abc"}""", remote.requests.last().arguments)
    assertTrue(route("Abrí este enlace en la iMac", shared = "sin enlaces") is PhoneRoute.Unsupported)
    assertTrue(route("Abrí este enlace en la iMac", shared = "javascript:alert(1)") is PhoneRoute.Unsupported)

    for ((index, text) in listOf("Apagá la pantalla de la iMac", "Apagá la iMac").withIndex()) {
      val slept = run(text, "mac-sleep-$index")
      assertEquals(text, PhoneActionOutcome.HANDOFF, slept.outcome)
      assertTrue(slept.message, "pantalla" in slept.message && "sigue encendida" in slept.message)
    }
    assertEquals(2, remote.requests.count { it.command == "POWER_OFF" })
  }

  @Test fun macOrdersNeverReachTvsAndNamesThatAreNoDeviceKeepTheLocalReading() = offMain {
    // Android TV (the default fixture) and Samsung keep their behavior; Mac-only orders are refused, not redirected.
    remote.device = { id -> defaultDevice(id).put("name", "Tele") }
    assertTrue(route("Pausá Spotify en la tele") is PhoneRoute.Unsupported)
    assertTrue(remote.requests.isEmpty())
    assertTrue(OmniremoteCommands.parse("Pausá Spotify")?.explicit != true)
    // «Subí el volumen de la música»: the phone's own reading stays, without asking Omniremote about «música».
    assertNull(route("Subí el volumen de la música", local = true))
    // An unknown device-like name is answered, never left to the phone.
    assertTrue(route("Pausá Spotify en la Mac", local = true) is PhoneRoute.Unsupported)
    val samsung = ID + 1
    remote.pages = mapOf(0L to (listOf(ID, samsung) to null))
    remote.macIds = setOf(samsung)
    remote.device = { id -> if (id == samsung) device(id, "SAMSUNG_TIZEN", listOf("GET_STATE", "KEY", "POWER_ON", "POWER_OFF"),
      listOf("controlReachable")).put("name", "Samsung").put("keys", JSONArray(listOf("VOL_UP", "VOL_DOWN", "MUTE")))
      else defaultDevice(id).put("name", "Tele") }
    InstinctDeviceCapabilities.omniremoteProvider.invalidate()
    val louder = run("Subí el volumen del Samsung", "samsung-step")
    assertEquals(louder.message, PhoneActionOutcome.COMPLETED, louder.outcome)
    assertEquals("""{"key":"VOL_UP"}""", remote.requests.last().arguments)
  }

  private class BindingContext(private val remote: Remote) :
    ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
    private var connection: ServiceConnection? = null
    /**
     * Every connection bound and not yet released. A disconnection releases its connection on the thread that saw it,
     * after the adapter may already have bound a new one: the release must match that older connection, not the last.
     */
    private val open = java.util.Collections.synchronizedList(mutableListOf<ServiceConnection>())
    var intent: Intent? = null
    var flags = 0
    var binds = 0
    @Volatile var unbinds = 0
    val released = CountDownLatch(1)
    var connect = true
    var bindAllowed = true

    override fun getApplicationContext(): Context = this

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
      intent = service
      this.flags = flags
      binds++
      connection = conn
      open += conn
      if (bindAllowed && connect) conn.onServiceConnected(checkNotNull(service.component), remote)
      return bindAllowed
    }

    override fun unbindService(conn: ServiceConnection) {
      assertTrue(open.remove(conn))
      unbinds++
      if (connection === conn) connection = null
      released.countDown()
    }

    fun disconnect() = connection!!.onServiceDisconnected(checkNotNull(intent?.component))
  }

  private data class Request(val executionId: String, val deviceId: Long, val command: String, val arguments: String)

  /** The Mac side of the fake service: media sources (Apple Music included, as Omniremote reports it), links, keys. */
  private class FakeMac {
    val commands = setOf("MAC_MEDIA_LIST", "MAC_MEDIA_STATE", "MAC_MEDIA_KEY", "MAC_MEDIA_REVEAL", "MAC_OPEN_LINK", "KEY", "POWER_OFF")
    val sources = mutableListOf<JSONObject>()
    /** Replaces the reply to one command name, once. */
    val once = mutableMapOf<String, (JSONObject) -> String>()

    fun source(id: String, service: String, playback: String) {
      sources += JSONObject().put("sourceId", id).put("service", service).put("playback", playback)
        .put("actions", JSONArray(listOf("PLAY", "PAUSE", "PLAY_PAUSE", "NEXT", "PREVIOUS")))
    }

    fun handle(command: String, args: JSONObject, state: JSONObject, id: String): String {
      once.remove(command)?.let { return it(args) }
      return when (command) {
        "MAC_MEDIA_LIST" -> reply(data = JSONObject().put("sources", JSONArray(sources.map { JSONObject(it.toString()) }))
          .put("issues", JSONArray()), id = id)
        "MAC_MEDIA_STATE" -> sources.firstOrNull { it.getString("sourceId") == args.getString("sourceId") }
          ?.let { reply(data = it, id = id) } ?: reply("REJECTED", "UNKNOWN_SOURCE", id = id)
        "MAC_MEDIA_REVEAL" -> reply("SENT", "DISPATCHED", id = id)
        "MAC_MEDIA_KEY" -> {
          val source = sources.firstOrNull { it.getString("sourceId") == args.getString("sourceId") }
            ?: return reply("REJECTED", "UNKNOWN_SOURCE", id = id)
          when (args.getString("key")) {
            "PLAY" -> source.put("playback", "PLAYING")
            "PAUSE" -> source.put("playback", "PAUSED")
            "PLAY_PAUSE" -> source.put("playback", if (source.getString("playback") == "PLAYING") "PAUSED" else "PLAYING")
            else -> return reply("SENT", "DISPATCHED", data = source, id = id)
          }
          reply(data = source, id = id)
        }
        "MAC_OPEN_LINK" -> reply("SENT", "DISPATCHED", id = id)
        "POWER_OFF" -> reply("SENT", "DISPATCHED", id = id)
        "KEY" -> when (args.getString("key")) {
          "VOL_UP", "VOL_DOWN" -> {
            val step = if (args.getString("key") == "VOL_UP") 6 else -6
            state.put("volume", (state.getInt("volume") + step).coerceIn(0, 100))
            reply(data = JSONObject().put("volume", state.getInt("volume")).put("muted", false), id = id)
          }
          "MUTE" -> { state.put("muted", !state.getBoolean("muted")); reply("SENT", "DISPATCHED", id = id) }
          else -> reply("UNSUPPORTED", "NOT_SUPPORTED", id = id)
        }
        else -> reply("UNSUPPORTED", "NOT_SUPPORTED", id = id)
      }
    }
  }

  private class Remote : IRemoteCommandService.Stub() {
    val mac = FakeMac()
    /** Devices answered by [mac] for KEY and POWER_OFF; MAC_* always are. */
    var macIds = setOf<Long>()
    var version = 1
    var versionCalls = 0
    /** A cold start of Omniremote's process: the handshake takes this long. */
    @Volatile var versionDelayMillis = 0L
    var authorized = true
    var pages = mapOf(0L to (listOf(ID) to null as Long?))
    var device: (Long) -> JSONObject = ::defaultDevice
    var failure: String? = null
    var stateFailure: String? = null
    var disconnectOnWrite: (() -> Unit)? = null
    var replyToWrite: ((String) -> String?)? = null
    var applyWrites = true
    val cursors = mutableListOf<Long>()
    val details = java.util.concurrent.CopyOnWriteArrayList<Long>()
    val requests = java.util.concurrent.CopyOnWriteArrayList<Request>()
    val lookups = mutableListOf<String>()
    private val ledger = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val state = JSONObject().put("power", true).put("volume", 32).put("muted", false)

    fun reportVolume(percent: Int, level: Int, max: Int) {
      state.put("volume", percent).put("volumeLevel", level).put("volumeMax", max)
    }

    override fun getApiVersion(): Int {
      assertFalse(Looper.myLooper() == Looper.getMainLooper())
      versionCalls++
      // Robolectric's clock: SystemClock.sleep moves the time the deadlines are measured with.
      if (versionDelayMillis > 0) android.os.SystemClock.sleep(versionDelayMillis)
      if (!authorized) throw SecurityException()
      return version
    }

    override fun listDevices(apiVersion: Int, afterDeviceId: Long): String {
      assertEquals(1, apiVersion)
      if (!authorized) throw SecurityException()
      cursors += afterDeviceId
      val (ids, next) = pages.getValue(afterDeviceId)
      return reply(data = JSONObject().put("devices", JSONArray(ids.map { JSONObject().put("deviceId", it) }))
        .put("nextAfterId", next ?: JSONObject.NULL))
    }

    override fun getDevice(apiVersion: Int, deviceId: Long): String {
      assertEquals(1, apiVersion)
      if (!authorized) throw SecurityException()
      details += deviceId
      return reply(data = device(deviceId))
    }

    override fun listApps(apiVersion: Int, deviceId: Long, afterAppId: Long): String = error("unused")

    override fun execute(apiVersion: Int, executionId: String, deviceId: Long, command: String, argumentsJson: String): String {
      assertEquals(1, apiVersion)
      if (!authorized) throw SecurityException()
      requests += Request(executionId, deviceId, command, argumentsJson)
      // The real ledger answers a repeated ID with the original execution.
      val toMac = command.startsWith("MAC_") || deviceId in macIds && command in mac.commands
      if (toMac) ledger[executionId]?.let { return it }
      val response = if (toMac) {
        mac.handle(command, JSONObject(argumentsJson), state, executionId)
      } else if (command == "GET_STATE" && stateFailure != null) {
        reply("UNCERTAIN", stateFailure!!, id = executionId)
      } else if (failure != null) {
        reply(if (command == "GET_STATE") "UNCERTAIN" else "REJECTED", failure!!, id = executionId)
      } else if (command == "GET_STATE") {
        reply(data = state, id = executionId)
      } else {
        if (applyWrites) when (command) {
          "POWER_ON" -> state.put("power", true)
          "POWER_OFF" -> state.put("power", false)
          "SET_VOLUME" -> state.put("volume", JSONObject(argumentsJson).getInt("level"))
          "SET_MUTE" -> state.put("muted", JSONObject(argumentsJson).getBoolean("muted"))
          "KEY" -> {
            assertEquals("MUTE", JSONObject(argumentsJson).getString("key"))
            state.put("muted", !state.getBoolean("muted"))
          }
          else -> fail("unexpected command $command")
        }
        reply("SENT", "DISPATCHED", id = executionId)
      }
      ledger[executionId] = response
      if (command != "GET_STATE") {
        disconnectOnWrite?.invoke()
        return replyToWrite?.invoke(executionId) ?: response
      }
      return response
    }

    fun forget(executionId: String) { ledger.remove(executionId) }

    override fun getExecution(apiVersion: Int, executionId: String): String {
      assertEquals(1, apiVersion)
      lookups += executionId
      if (!authorized) throw SecurityException()
      return ledger[executionId] ?: reply("REJECTED", "UNKNOWN_EXECUTION", id = executionId)
    }
  }

  private fun params(key: String, value: Any) = JSONObject().put("device", TV).put(key, value)

  private fun offMain(test: () -> Unit) {
    val executor = Executors.newSingleThreadExecutor()
    try {
      executor.submit(test).get(15, TimeUnit.SECONDS)
    } finally {
      executor.shutdownNow()
    }
  }

  companion object {
    private const val ID = 9_007_199_254_740_993L
    private const val TV = "omniremote:9007199254740993"
    private val power = InstinctCapabilities.specs.getValue("omniremote_power")
    private val volume = InstinctCapabilities.specs.getValue("omniremote_volume")
    private val mute = InstinctCapabilities.specs.getValue("omniremote_mute")

    private fun macDevice(id: Long) = device(id, "MACOS", listOf("GET_STATE", "KEY", "POWER_ON", "POWER_OFF", "SET_VOLUME",
      "SET_MUTE", "MAC_OPEN_LINK", "MAC_MEDIA_LIST", "MAC_MEDIA_STATE", "MAC_MEDIA_KEY", "MAC_MEDIA_REVEAL"),
      listOf("controlReachable", "volume", "muted")).put("name", "iMac").put("room", "Estudio")
      .put("keys", JSONArray(listOf("VOL_UP", "VOL_DOWN", "MUTE", "PLAY", "PAUSE", "PLAY_PAUSE")))

    private fun defaultDevice(id: Long) = device(id, "ANDROID_TV",
      listOf("GET_STATE", "POWER_ON", "POWER_OFF", "SET_VOLUME", "SET_MUTE"), listOf("power", "volume", "muted"))

    private fun device(id: Long, type: String, commands: List<String>, fields: List<String>) = JSONObject()
      .put("deviceId", id).put("type", type).put("commands", JSONArray(commands)).put("stateFields", JSONArray(fields))

    private fun reply(status: String = "VERIFIED", code: String = "OK", data: JSONObject? = null, id: String? = null) =
      JSONObject().put("apiVersion", 1).put("status", status).put("code", code).put("data", data).put("executionId", id).toString()
  }
}
