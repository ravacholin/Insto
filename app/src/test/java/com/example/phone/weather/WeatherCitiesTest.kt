package com.example.phone.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.106.0: which city a name says, with rows as Open-Meteo's geocoder answered them on 29/12/2026. */
class WeatherCitiesTest {
  private fun city(name: String, code: String, country: String, population: Long, feature: String = "PPLA", region: String? = null) =
    WeatherCity(name, WeatherPoint(1.0, 2.0), code, country, region, feature, population)
  private fun pick(name: String, vararg rows: WeatherCity) = WeatherCities.pick(WeatherCities.said(name), rows.toList())
  private fun label(pick: WeatherCities.Pick) = (pick as? WeatherCities.Pick.One)?.city?.label

  @Test fun onlyAClearlyMainCityWithThatNameIsChosen() {
    val madrid = city("Madrid", "ES", "España", 3_255_944, "PPLC")
    assertEquals("Madrid, España", label(pick("madrid", madrid, city("Madrid", "CO", "Colombia", 135_000))))
    val several = pick("valencia", city("Valencia", "ES", "España", 824_340), city("Valencia", "VE", "Venezuela", 1_619_470)) as WeatherCities.Pick.Several
    assertTrue(!several.sameCountry)
    assertEquals("Santiago de Chile, Chile", label(pick("santiago", city("Santiago de Chile", "CL", "Chile", 4_837_295, "PPLC"), city("Santiago", "PH", "Filipinas", 108_414))))
    assertEquals(WeatherCities.Pick.None, pick("roma", city("La Romana", "DO", "República Dominicana", 208_437), city("Roma", "IT", "Italia", 9, "AIRP")))
    assertEquals("A hamlet abroad is not an answer", WeatherCities.Pick.None, pick("fiesta", city("Fiesta", "MX", "México", 12, "PPL")))
    assertEquals("São Paulo, Brasil", label(pick("san pablo", city("São Paulo", "BR", "Brasil", 12_400_232))))
  }

  @Test fun theCountrySaidIsRespectedWithAndWithoutAComma() {
    val rows = arrayOf(city("Córdoba", "AR", "Argentina", 2_106_734), city("Córdoba", "ES", "España", 325_708), city("Córdoba", "MX", "México", 204_721))
    assertEquals("Córdoba, España", label(pick("cordoba, espana", *rows)))
    assertEquals("Córdoba, México", label(pick("cordoba, mexico", *rows)))
    assertEquals(WeatherCities.Said("cordoba", "ES"), WeatherCities.withoutComma("cordoba de espana"))
    assertEquals(WeatherCities.Said("nueva york", "US"), WeatherCities.withoutComma("nueva york estados unidos"))
    assertNull(WeatherCities.withoutComma("mar del plata"))
    assertEquals(WeatherCities.Said("cordoba", region = "cordoba"), WeatherCities.said("cordoba, cordoba"))
    assertEquals("A country is not a city", WeatherCities.Pick.None, pick("mexico", city("Mexico", "US", "Estados Unidos", 11_660)))
    assertEquals("Springfield, Estados Unidos", label(pick("springfield, illinois", city("Springfield", "US", "Estados Unidos", 170_188, region = "Missouri"),
      city("Springfield", "US", "Estados Unidos", 114_394, region = "Illinois"))))
  }

  @Test fun theAnswerIsReadAsDocumented() {
    val read = OpenMeteoGeocoder.parse("""{"results":[{"id":3117735,"name":"Madrid","latitude":40.4165,"longitude":-3.70256,"feature_code":"PPLC",
      "country_code":"ES","timezone":"Europe/Madrid","population":3255944,"country":"España","admin1":"Comunidad Autónoma de Madrid"},{"name":"sin coordenadas"}],"generationtime_ms":0.1}""").single()
    assertEquals("Madrid, España" to WeatherPoint(40.4165, -3.70256), read.label to read.point)
    assertEquals(emptyList<WeatherCity>(), OpenMeteoGeocoder.parse("""{"generationtime_ms":0.045447}"""))
    assertEquals("https://geocoding-api.open-meteo.com/v1/search?name=nueva+york&count=20&language=es&format=json&countryCode=US",
      OpenMeteoGeocoder.url("nueva york", "US"))
  }
}
