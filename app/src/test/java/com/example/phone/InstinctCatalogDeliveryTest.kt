package com.example.phone

import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.103.1: when the catalog is published again, and what a failed publication is. A false clock and a false script. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class InstinctCatalogDeliveryTest {
  @get:Rule val folder = TemporaryFolder()
  private var now = 1_800_000_000_000L
  private var last = InstinctCatalogPublisher.Last.NONE
  private val posts = mutableListOf<JSONObject>()
  private var answer: () -> InstinctLogClient.Raw = { InstinctLogClient.Raw.Body("""{"ok":true,"catalogo":"guardado"}""") }

  private fun deliver(catalog: InstinctCatalogJson, force: Boolean = false) =
    InstinctCatalogPublisher.deliver(catalog, last, "clave", now, force) { posts += JSONObject(it); answer() }
      // What the file keeps between two attempts.
      .also { (_, next) -> last = InstinctCatalogPublisher.Last.parse(next.json()); assertEquals(next, last) }.first

  /** The catalog as the runtime builds it: the health of now in the JSON, and the keys of what is a change. */
  private fun CapabilityHealthEngine.catalog(): InstinctCatalogJson {
    val rows = snapshots.value.diagnostics
    fun keys(ids: Set<String>) = ids.mapNotNull { id -> rows[id]?.publicationKey()?.let { id to it } }.toMap()
    return InstinctProtocolCatalog.json(emptyList(), InstinctAutonomyPolicy(), InstinctCatalogChannels(mailbox = true), "1.103.1",
      capabilityHealth = mapOf("volume" to result("volume").wire()), operationsHealth = mapOf("instinct.channel" to result("instinct.channel").wire()),
      healthKeys = InstinctCatalogHealthKeys(keys(setOf("volume")), keys(setOf("instinct.channel"))))
  }

  @Test fun aDayOfGoodPollsPublishesOnceAndALostPermissionAtOnce() = runTest {
    var volume = HealthObservation(HealthCode.PREFLIGHT, authorized = true)
    val engine = CapabilityHealthEngine(backgroundScope, HealthStore(File(folder.root, "health.json")),
      listOf(HealthCheck("volume") { volume }, HealthCheck("instinct.channel") { HealthObservation(HealthCode.PREFLIGHT) }),
      disk = StandardTestDispatcher(testScheduler), wallClock = { now }, release = HealthRelease("1.103.1", 139, "ccc"))
    val canonical = mutableSetOf<String>()
    suspend fun poll(code: HealthCode) {
      engine.record("instinct.channel", HealthObservation(code, HealthEvidence.TRANSPORT), 100, HealthStage.EXECUTION)
      canonical += engine.catalog().canonical
      deliver(engine.catalog())
    }
    repeat(24 * 4) { quarter ->
      if (quarter % 4 == 0) engine.check("volume", refresh = true)
      if (quarter == 30) engine.record("volume", HealthObservation(HealthCode.VERIFIED, HealthEvidence.EXECUTION), 20, HealthStage.EXECUTION)
      poll(if (quarter == 50) HealthCode.NETWORK else HealthCode.VERIFIED)
      now += 15 * 60_000L
    }
    assertTrue("The dates of the JSON did change", canonical.size > 1)
    assertEquals(1, posts.size)

    volume = HealthObservation(HealthCode.PERMISSION, authorized = false)
    engine.check("volume", refresh = true)
    assertTrue(deliver(engine.catalog()) is InstinctCatalogPublisher.Outcome.Published)
    assertEquals(2, posts.size)
    volume = HealthObservation(HealthCode.PREFLIGHT, authorized = true)
    engine.check("volume", refresh = true)
    assertTrue("Getting it back too", deliver(engine.catalog()) is InstinctCatalogPublisher.Outcome.Published)
  }

  @Test fun afterAFailureTheNextAttemptPublishesTheSameHash() {
    val catalog = InstinctProtocolCatalog.json(emptyList(), instoVersion = "1.103.1")
    deliver(catalog)
    assertEquals(InstinctCatalogPublisher.Outcome.Unchanged, deliver(catalog))
    answer = { InstinctLogClient.Raw.Failed(InstinctLogClient.Failure.NETWORK) }
    deliver(catalog, force = true)
    assertEquals(HealthCode.NETWORK, last.code)
    assertEquals(catalog.hash, last.hash)
    // The script answers «igual» and writes nothing: that clears the failure.
    answer = { InstinctLogClient.Raw.Body("""{"ok":true,"catalogo":"igual"}""") }
    assertTrue(deliver(catalog) is InstinctCatalogPublisher.Outcome.Published)
    assertNull(last.failure)
    assertNull(last.code)
    assertEquals(InstinctCatalogPublisher.Outcome.Unchanged, deliver(catalog))
    assertEquals(3, posts.size)
  }

  @Test fun aFailureKeepsItsCause() {
    val catalog = InstinctProtocolCatalog.json(emptyList(), instoVersion = "1.103.1")
    fun cause(raw: InstinctLogClient.Raw): HealthCode { answer = { raw }; return (deliver(catalog) as InstinctCatalogPublisher.Outcome.Failed).code }
    assertEquals(HealthCode.NETWORK, cause(InstinctLogClient.Raw.Failed(InstinctLogClient.Failure.NETWORK)))
    assertEquals(HealthCode.RATE_LIMIT, cause(InstinctLogClient.Raw.Failed(InstinctLogClient.Failure.HTTP, 429)))
    assertEquals(HealthCode.PROVIDER_DOWN, cause(InstinctLogClient.Raw.Failed(InstinctLogClient.Failure.HTTP, 503)))
    assertEquals(HealthCode.CREDENTIAL_REJECTED, cause(InstinctLogClient.Raw.Body("""{"ok":false,"error":"token"}""")))
    assertEquals(HealthCode.RESPONSE, cause(InstinctLogClient.Raw.Body("esto no es JSON")))
  }

  @Test fun aFileFromBefore1103_1IsReadAndItsWordsSayTheCause() {
    fun old(reason: String) = InstinctCatalogPublisher.Last.parse("""{"hash":"${"a".repeat(64)}","at":5,"failure":"$reason"}""")
    assertEquals(HealthCode.NETWORK, old("sin red").code)
    assertEquals(HealthCode.RATE_LIMIT, old("HTTP 429").code)
    assertEquals(HealthCode.PROVIDER_DOWN, old("HTTP 502").code)
    assertEquals(HealthCode.CREDENTIAL_REJECTED, old("token rechazado").code)
    assertEquals(HealthCode.CONFIG, old(InstinctCatalogPublisher.OLD_SCRIPT).code)
    assertNull(InstinctCatalogPublisher.Last.parse("""{"hash":"${"a".repeat(64)}","at":5}""").code)
    assertEquals(InstinctCatalogPublisher.Last.NONE, InstinctCatalogPublisher.Last.parse("roto"))
  }
}
