package com.example.ui.screens

import com.example.phone.InfoAnswer
import com.example.phone.weather.DayForecast
import com.example.phone.weather.SmnDate
import com.example.phone.weather.SmnWeatherReply
import com.example.phone.weather.WeatherSource
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InicioForecastTest {
  @Test fun updatingOneDayKeepsTheOtherAndRetainsTheLastValidReplyOnFailure() {
    val today = InicioForecast()
    val tomorrow = InicioForecast()
    val reply = SmnWeatherReply("Máxima de 24°", answered = true, source = WeatherSource.SMN)
    val updatedToday = today.received(reply, 100)
    assertNull(tomorrow.reply)
    val failure = updatedToday.received(SmnWeatherReply("Sin conexión", answered = false), 200)
    assertEquals(reply, failure.reply)
    assertEquals("Sin conexión", failure.error)
    assertEquals(200L, failure.completedAt)
    assertNull(failure.received(reply, 300).error)
  }

  @Test fun aSavedReplyIsIdentifiedAsStaleEvenOnTheFirstLoad() {
    val saved = SmnWeatherReply("Último dato guardado", answered = true, source = WeatherSource.SAVED)
    val forecast = InicioForecast().received(saved, 100)
    assertEquals(saved, forecast.reply)
    assertNotNull(forecast.error)
  }

  private val at = 1_800_000_000_000L
  private fun day(date: LocalDate, max: Int) = SmnWeatherReply("", true, source = WeatherSource.SMN, place = "Rosario, Santa Fe",
    forecast = DayForecast(SmnDate(date.year, date.monthValue, date.dayOfMonth), WeatherSource.SMN, "Rosario", minCelsius = null,
      maxCelsius = BigDecimal(max), description = "Nublado", rainPercent = 40, issuedAtMillis = at))
  private val now = SmnWeatherReply("Hay 28 grados", true, InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Clima", "28,3 °C", spoken = ""), at,
    source = WeatherSource.SMN, place = "Rosario, Santa Fe")

  /** 1.106.0: the last good cover opens the next one, for the same place, the same date and with its age. */
  @Test fun theCoverIsKeptForItsPlaceAndItsDate() {
    val monday = LocalDate.of(2026, 12, 28)
    val saved = CoverWeather.of("HABITUAL|rosario", "Rosario, Santa Fe", InicioForecast(now, 1),
      listOf(InicioForecast(day(monday, 30), 1), InicioForecast(day(monday.plusDays(1), 26), 1)), at)!!
    val read = CoverWeather.read(JSONObject(saved.json().toString()), "HABITUAL|rosario")!!
    assertEquals(saved, read)
    val shown = read.current(at + 3 * 3_600_000L)!!
    assertEquals("28°", InicioText.temperature(shown.reply!!.display!!.headline))
    assertEquals(at, shown.kept)
    assertEquals("hace 3 h", CoverWeather.age(at, at + 3 * 3_600_000L))
    assertNull("Over twelve hours", read.current(at + 12 * 3_600_000L + 1))
    assertEquals("máx. 30", read.forecast(monday)!!.line().take(7))
    // The day after, what was «tomorrow» is today, and there is no other tomorrow.
    assertEquals(BigDecimal(26), read.forecast(monday.plusDays(1))!!.reply!!.forecast!!.maxCelsius)
    assertNull(read.forecast(monday.plusDays(2)))
    // Another mode, another habitual locality or a phone that moved.
    assertNull(CoverWeather.read(saved.json(), "ADAPTIVE|rosario"))
    assertNull(CoverWeather.read(JSONObject(), "HABITUAL|rosario"))
    // A failure or a kept reading is not saved again as if it were new, and one of another place is not mixed in.
    val failed = shown.received(null, 5)
    assertEquals(at, failed.kept)
    assertNull(CoverWeather.of("HABITUAL|rosario", "Rosario, Santa Fe", failed, emptyList(), at + 9, saved))
    assertNull(CoverWeather.of("HABITUAL|cordoba", "Córdoba", InicioForecast(now, 1), emptyList(), at))
    val later = CoverWeather.of("HABITUAL|rosario", "Rosario, Santa Fe", InicioForecast(now.copy(observedAtMillis = at + 9), 1), emptyList(), at + 9, saved)!!
    assertEquals(at + 9, later.measuredAt)
    assertEquals(saved.days.map { it.at }.toSet(), later.days.map { it.at }.toSet())
    // This opening's own reading takes its place.
    assertNull(failed.received(now, 6).kept)
  }

  private val minute = 60_000L

  /** Each reading's minute, with [answers] deciding which ones fail (the last one repeats). */
  private fun TestScope.readings(answers: List<Boolean>, online: () -> Boolean = { true }, back: MutableStateFlow<Int> = MutableStateFlow(0),
    pulls: MutableStateFlow<Int> = MutableStateFlow(0)): Pair<List<Pair<Long, Boolean>>, Job> {
    val asked = mutableListOf<Pair<Long, Boolean>>()
    var state = InicioForecast()
    val job = launch {
      keepReading(30 * minute, minute, { state }, online, back, pulls, { testScheduler.currentTime }) { refresh ->
        val good = answers[asked.size.coerceAtMost(answers.lastIndex)]
        asked += testScheduler.currentTime / minute to refresh
        state.received(if (good) now else null, testScheduler.currentTime).also { state = it }
      }
    }
    return asked to job
  }

  @Test fun aSourceThatFailsIsAskedAgainSoonAndThenAtTheUsualInterval() = runTest {
    val (asked, job) = readings(listOf(false))
    advanceTimeBy(80 * minute)
    assertEquals(listOf(0L, 2L, 7L, 17L, 47L, 77L), asked.map { it.first })
    job.cancel()
    val (recovered, second) = readings(listOf(false, true, false))
    val start = testScheduler.currentTime / minute
    advanceTimeBy(40 * minute)
    assertEquals("A good reading starts over", listOf(0L, 2L, 32L, 34L, 39L), recovered.map { it.first - start })
    // Not visible: nothing else is asked.
    second.cancel()
    advanceTimeBy(100 * minute)
    assertEquals(5, recovered.size)
  }

  @Test fun theNetworkThatComesBackAsksOncePerReturn() = runTest {
    var online = false
    val back = MutableStateFlow(0)
    val (asked, job) = readings(listOf(false, false, true), { online }, back)
    advanceTimeBy(9 * minute)
    assertEquals("Without network it waits for it", listOf(0L), asked.map { it.first })
    online = true
    back.value++
    advanceTimeBy(minute)
    assertEquals(listOf(0L, 9L), asked.map { it.first })
    advanceTimeBy(5 * minute)
    assertEquals(listOf(0L, 9L, 11L), asked.map { it.first })
    // With a good reading on the cover the network's return asks nothing.
    back.value++
    advanceTimeBy(10 * minute)
    assertEquals(3, asked.size)
    job.cancel()
  }

  @Test fun pullingDownAsksAtOncePastTheCaches() = runTest {
    val pulls = MutableStateFlow(0)
    val (asked, job) = readings(listOf(true), pulls = pulls)
    advanceTimeBy(3 * minute)
    pulls.value++
    advanceTimeBy(minute)
    assertEquals(listOf(0L to false, 3L to true), asked)
    advanceTimeBy(30 * minute)
    assertEquals(33L to false, asked.last())
    job.cancel()
  }
}
