package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteParserTest {
  private fun route(text: String) = (PhoneCommandParser().parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Route

  @Test fun destinationsAndModes() {
    assertEquals(PhoneCommand.Route("casa"), route("¿Cuánto tardo a casa?"))
    assertEquals(PhoneCommand.Route("expanish", TravelMode.TRANSIT), route("¿Cuánto tardo en colectivo a Expanish?"))
    assertEquals(PhoneCommand.Route("lo de juan", TravelMode.WALKING), route("cuánto tardo caminando hasta lo de Juan"))
    assertEquals(PhoneCommand.Route("trabajo", TravelMode.BICYCLING), route("en cuánto llego al trabajo en bici"))
    assertEquals(PhoneCommand.Route("palermo", TravelMode.DRIVING), route("¿cuánto tardo en auto a Palermo?"))
    assertNull(RouteParser.parse("cuanto cuesta un cafe"))
  }

  @Test fun arrivalQuestionsAreEquivalent() {
    val phrases = listOf("cuándo llego", "cuando llego", "en cuánto llego", "con que demora llego",
      "a qué hora llego", "cuánto tardo", "cuánto demoro", "cuánto me falta para llegar",
      "cuánto tiempo falta para llegar")
    for (phrase in phrases) {
      val request = "$phrase al trabajo en bici"
      val expected = PhoneCommand.Route("trabajo", TravelMode.BICYCLING)
      assertEquals(request, expected, route(request))
      assertEquals(request, expected, route("¿$request?"))
      assertNull(request, RequestSafetyPolicy.refusal(request))
    }
    assertNull(route("cuando llego a casa si llueve"))
    assertNull(route("no calcules con qué demora llego a casa"))
    assertNull(RouteParser.parse("cuanto hay"))
  }

  @Test fun arrivalQuestionKeepsTransportWhileWaitingForDestination() {
    val conversation = ConversationSession()
    val first = conversation.accept("con qué demora llego en bici") as ConversationResult.Prompt
    assertEquals("¿A dónde? Por ejemplo, al trabajo.", first.message)
    val reply = conversation.accept("al trabajo") as ConversationResult.Plan
    assertEquals(listOf(PhoneCommand.Route("trabajo", TravelMode.BICYCLING)), reply.commands)
  }

  @Test fun targets() {
    val saved = mapOf("casa" to "Bonpland 1500", "trabajo" to "Expanish, Viamonte 927")
    assertEquals(RouteDestinations.Target.Saved("casa"), RouteDestinations.target("mi casa", saved))
    assertEquals(RouteDestinations.Target.Saved("trabajo"), RouteDestinations.target("Expanish", saved))
    assertEquals(RouteDestinations.Target.Contact("juan"), RouteDestinations.target("lo de Juan", saved))
    assertEquals(RouteDestinations.Target.Free("Obelisco"), RouteDestinations.target("Obelisco", saved))
  }

  @Test fun metricWording() {
    assertEquals("850 m", RouteText.distance(853))
    assertEquals("12,4 km", RouteText.distance(12_400))
    assertEquals("25 min", RouteText.duration(1_490))
    assertEquals("1 h 10 min", RouteText.duration(4_200))
    assertEquals(1234L, RouteText.seconds("1234s"))
  }

  @Test fun cacheLastsFiveMinutes() {
    var now = 0L
    val cache = RouteCache(clock = { now })
    val key = cache.key(-34.6037, -58.3816, "Casa", TravelMode.DRIVING)
    cache.put(key, 600, 5_000)
    assertEquals(600L, cache.get(cache.key(-34.6036, -58.3816, "casa", TravelMode.DRIVING))?.seconds)
    now = RouteCache.TTL_MILLIS + 1
    assertNull(cache.get(key))
  }
}
