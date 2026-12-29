package com.example

import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.data.emptyLearnedPhrasesForTest

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.phone.DecisionClassifier
import com.example.phone.HybridPhoneRouter
import com.example.phone.InfoAnswer
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import com.example.phone.weather.SmnWeatherReply
import com.example.phone.weather.WeatherQueries
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The floating surface answers SMN queries locally: no Gemini, no Instinct, no activity. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FloatingWeatherTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  private class FakeWeather : WeatherQueries {
    val requests = mutableListOf<PhoneCommand.Platform>()
    val refreshes = mutableListOf<PhoneCommand.Platform>()
    val reply = CompletableDeferred<SmnWeatherReply>()
    override suspend fun answer(command: PhoneCommand.Platform): SmnWeatherReply { requests += command; return reply.await() }
    override suspend fun refresh(command: PhoneCommand.Platform): SmnWeatherReply {
      refreshes += command
      return reply.await()
    }
  }

  private fun viewModel(weather: WeatherQueries) = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(),
    hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { error("SMN queries never reach Gemini Decisions") }),
    weather = weather)

  @Test fun temperaturaSeConsultaYSeMuestraEnLaSuperficie() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val weather = FakeWeather()
    val vm = viewModel(weather)
    try {
      vm.updateFloatingText("¿Cuál es la sensación térmica?"); vm.sendFloatingText { fail("Must not be sent to Instinct") }; runCurrent()
      assertEquals(listOf(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParser.FEELS_LIKE)), weather.requests)
      assertEquals(FloatingMode.SENDING, vm.floatingAssistant.value.mode)
      assertEquals("Consultando el SMN…", vm.floatingAssistant.value.status)
      weather.reply.complete(SmnWeatherReply("Según el SMN, la sensación térmica en Buenos Aires es de 28,4 grados (medición de las 12:00).", true))
      runCurrent()
      val state = vm.floatingAssistant.value
      assertEquals(FloatingMode.IDLE, state.mode)
      assertEquals("Según el SMN, la sensación térmica en Buenos Aires es de 28,4 grados (medición de las 12:00).", state.status)
      // A reply without a layout still reaches the panel's answer card, at reading size.
      assertEquals(state.status, state.answer?.spoken)
      assertNull(state.error)
      assertEquals("", state.text)
      vm.runInfoAction(checkNotNull(state.answer).actions.single { it.label == "Actualizar" })
      runCurrent()
      assertEquals(weather.requests, weather.refreshes)
      assertEquals(1, weather.refreshes.size)
      assertNull("No browser, WhatsApp or other app", shadowOf(app).nextStartedActivity)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  /** 1.105.0: the rest of the day completes the card on screen, for its own request only and without saying it again. */
  @Test fun laTarjetaSeCompletaSobreSiMisma() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val rest = CompletableDeferred<Unit>()
    fun card(vararg rows: String) = InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Clima", "28 °C", rows = rows.map { InfoAnswer.Row(it, "x") }, spoken = "Hay 28.")
    val weather = object : WeatherQueries {
      override suspend fun answer(command: PhoneCommand.Platform): SmnWeatherReply = error("The panel asks for the card")
      override fun cards(command: PhoneCommand.Platform, refresh: Boolean) = flow {
        emit(SmnWeatherReply("Hay 28.", true, card("Hoy")))
        rest.await()
        emit(SmnWeatherReply("Hay 28.", true, card("Hoy", "Mañana")))
      }
    }
    val vm = viewModel(weather)
    try {
      vm.updateFloatingText("clima"); vm.sendFloatingText { fail("Must not be sent to Instinct") }; runCurrent()
      assertEquals(FloatingMode.IDLE, vm.floatingAssistant.value.mode)
      assertEquals(listOf("Hoy"), vm.floatingAssistant.value.answer?.rows?.map { it.lead })
      rest.complete(Unit); runCurrent()
      assertEquals(listOf("Hoy", "Mañana"), vm.floatingAssistant.value.answer?.rows?.map { it.lead })
      assertEquals("Hay 28.", vm.floatingAssistant.value.status)
      assertEquals(3, vm.floatingAssistant.value.answer?.actions?.size)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun unFalloConservaElPedidoParaReintentar() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val weather = FakeWeather()
    val vm = viewModel(weather)
    try {
      vm.updateFloatingText("Decime si va a llover"); vm.sendFloatingText { fail("Must not be sent to Instinct") }; runCurrent()
      assertEquals(listOf(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)), weather.requests)
      weather.reply.complete(SmnWeatherReply("El SMN no permitió la consulta automática del pronóstico en este momento.", false))
      runCurrent()
      val state = vm.floatingAssistant.value
      assertEquals("El SMN no permitió la consulta automática del pronóstico en este momento.", state.error)
      assertEquals("Decime si va a llover", state.text)
      assertNull(shadowOf(app).nextStartedActivity)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun unaRespuestaTardiaSeDescartaSiCambioLaGeneracion() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val weather = FakeWeather()
    val vm = viewModel(weather)
    try {
      vm.updateFloatingText("¿Qué temperatura hace?"); vm.sendFloatingText { fail("Must not be sent to Instinct") }; runCurrent()
      vm.dismissFloatingAssistant()
      weather.reply.complete(SmnWeatherReply("Según el SMN, en Buenos Aires hay 28,3 grados (medición de las 12:00).", true))
      runCurrent()
      assertNotEquals("Según el SMN, en Buenos Aires hay 28,3 grados (medición de las 12:00).", vm.floatingAssistant.value.status)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }

  @Test fun otroDiaSeExplicaSinConsultar() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    val weather = FakeWeather()
    val vm = viewModel(weather)
    try {
      vm.updateFloatingText("¿probabilidad de lluvia el sábado?"); vm.sendFloatingText { fail("Must not be sent to Instinct") }; runCurrent()
      assertTrue(weather.requests.isEmpty())
      // The limit is explained as the reason, not as an error, and the panel offers to ask Instinct instead.
      val state = vm.floatingAssistant.value
      assertNull(state.error)
      assertEquals(WeatherIntentParser.RAIN_SCOPE, state.instinctReason)
      assertEquals("¿probabilidad de lluvia el sábado?", state.instinctChoice)
      assertFalse(state.instinctHasAudio)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }
}
