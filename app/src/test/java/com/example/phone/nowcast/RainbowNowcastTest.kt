package com.example.phone.nowcast

import com.example.phone.weather.WeatherPoint
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The documented shape, without the real service: there is no key here. */
class RainbowNowcastTest {
  private val good = """{"forecast":[
    {"timestampBegin":1798567200,"timestampEnd":1798567260,"precipRate":0.0,"precipType":"rain"},
    {"timestampBegin":1798567260,"timestampEnd":1798567320,"precipRate":1.5,"precipType":"graupel"}],"summary":{"intensity":"light"}}"""

  private var sent: Request? = null
  private fun source(code: Int, body: String = "", vararg headers: Pair<String, String>) = RainbowNowcast({ "clave-secreta" }, Interceptor { chain ->
    sent = chain.request()
    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
      .apply { headers.forEach { (name, value) -> header(name, value) } }.body(body.toResponseBody("application/json".toMediaType())).build()
  })
  private fun ask(source: RainbowNowcast) = runBlocking { source.forecast(WeatherPoint(-34.604, -58.38)) }
  private fun failure(code: Int, body: String = "", vararg headers: Pair<String, String>) = ask(source(code, body, *headers)) as NowcastReply.Failed

  @Test fun `longitude goes first and the key only in its header`() {
    val slots = (ask(source(200, good)) as NowcastReply.Forecast).slots
    assertEquals(listOf(0.0, 1.5), slots.map { it.rate })
    assertEquals(1_798_567_200_000L, slots.first().beginMillis)
    assertEquals("a type nobody listed is kept", "graupel", slots.last().type)
    assertEquals("https://api.rainbow.ai/nowcast/v1/precip-global/-58.380/-34.604", sent!!.url.toString())
    assertEquals("clave-secreta", sent!!.header("Ocp-Apim-Subscription-Key"))
    assertFalse("clave-secreta" in sent!!.url.toString())
  }

  @Test fun `the snapshot is a time or nothing, and its key goes in the header too`() {
    fun snapshot(code: Int, body: String) = runBlocking { source(code, body).snapshot() }
    assertEquals(1_798_567_200L, snapshot(200, """{"snapshot":1798567200}"""))
    assertEquals("https://api.rainbow.ai/tiles/v1/snapshot?layer=precip-global", sent!!.url.toString())
    assertEquals("clave-secreta", sent!!.header("Ocp-Apim-Subscription-Key"))
    for ((code, body) in listOf(200 to "{}", 200 to "<html>", 200 to """{"snapshot":"x"}""", 200 to " ".repeat(5_000), 401 to "", 429 to "", 500 to ""))
      assertNull(snapshot(code, body))
    assertNull(runBlocking { RainbowNowcast({ "clave" }, Interceptor { throw SocketTimeoutException("timeout") }).snapshot() })
    assertNull(runBlocking { RainbowNowcast({ null }).snapshot() })
  }

  @Test fun `a missing or invalid value is null and never zero`() {
    val slots = RainbowNowcast.parse("""{"forecast":[
      {"timestampBegin":100,"timestampEnd":160},
      {"timestampBegin":160,"timestampEnd":220,"precipRate":-1},
      {"timestampBegin":220,"timestampEnd":280,"precipRate":"0"},
      {"timestampBegin":280,"timestampEnd":340,"precipRate":null},
      {"timestampBegin":400,"timestampEnd":340,"precipRate":1},
      {"timestampEnd":340,"precipRate":1}, 7]}""")!!
    assertEquals(listOf<Double?>(null, null, null, null), slots.map { it.rate })
  }

  @Test fun `a cut or strange answer is not a forecast`() {
    assertNull(RainbowNowcast.parse(good.take(150)))
    for (text in listOf("", "[]", "{}", """{"forecast":[]}""", """{"forecast":"x"}""", "<html>")) assertNull(text, RainbowNowcast.parse(text))
    assertEquals(NowcastError.MALFORMED, failure(200, good.take(150)).error)
    assertEquals(NowcastError.MALFORMED, failure(200, " ".repeat(RainbowNowcast.MAX_BYTES + 1)).error)
  }

  @Test fun `each error says what happened`() {
    assertEquals(NowcastError.KEY, failure(401).error)
    assertEquals(NowcastError.KEY, failure(403).error)
    assertEquals(NowcastError.NO_COVERAGE, failure(404).error)
    assertEquals(NowcastReply.Failed(NowcastError.QUOTA, 7_200_000L), failure(429, "", "Retry-After" to "7200"))
    assertEquals(NowcastReply.Failed(NowcastError.QUOTA), failure(429))
    assertEquals(NowcastError.SERVER, failure(503).error)
    assertEquals("redirects are not followed", NowcastError.SERVER, failure(302, "", "Location" to "https://example.com/").error)
    val slow = RainbowNowcast({ "clave" }, Interceptor { throw SocketTimeoutException("timeout") })
    assertEquals(NowcastError.NETWORK, (ask(slow) as NowcastReply.Failed).error)
    assertTrue((ask(RainbowNowcast({ null })) as NowcastReply.Failed).error == NowcastError.KEY)
  }
}
