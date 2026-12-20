package com.example.phone

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

/** The shared HTTP client tries IPv4 before IPv6, so a network with broken IPv6 does not time out every provider. */
class PreferIpv4DnsTest {
  private fun ip(text: String) = InetAddress.getByName(text)

  @Test fun ipv4VaPrimeroSinPerderNingunaDireccion() {
    val v6a = ip("2001:db8::1"); val v4a = ip("192.0.2.1"); val v6b = ip("2001:db8::2"); val v4b = ip("192.0.2.2")
    assertEquals(listOf(v4a, v4b, v6a, v6b), PreferIpv4Dns.order(listOf(v6a, v4a, v6b, v4b)))
    assertEquals(listOf(v6a, v6b), PreferIpv4Dns.order(listOf(v6a, v6b)))
    assertEquals(emptyList<InetAddress>(), PreferIpv4Dns.order(emptyList()))
  }
}
