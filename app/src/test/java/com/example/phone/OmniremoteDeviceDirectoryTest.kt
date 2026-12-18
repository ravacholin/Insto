package com.example.phone

import com.example.phone.OmniremoteAdapter.Control
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picker's list of Omniremote devices: read from the provider's catalogue, by id, never sending an order. */
class OmniremoteDeviceDirectoryTest {
  private val tv = OmniremoteAdapter.Device("omniremote:2", setOf(Control.POWER, Control.VOLUME_STEP), "Tele", "Living",
    type = "ANDROID_TV")
  private val mac = OmniremoteAdapter.Device("omniremote:1", setOf(Control.MEDIA, Control.DISPLAY_SLEEP), "iMac",
    type = "MACOS")

  @Test fun listsTheRegisteredDevicesByNameWithTheirAliasesAndStableIds() {
    var reads = 0
    val directory = OmniremoteDeviceDirectory({ reads++; listOf(tv, mac, tv, tv.copy(id = "Tele del living")) },
      { mapOf("omniremote:2" to listOf("la tele")) })
    val state = directory.read() as OmniremoteDeviceDirectory.State.Ready
    assertEquals(listOf("omniremote:1", "omniremote:2"), state.devices.map { it.id })
    assertEquals("Tele · Living", state.devices[1].name)
    assertEquals(listOf("la tele"), state.devices[1].aliases)
    assertTrue(state.devices[0].mac)
    assertEquals("Mac", state.devices[0].kind)
    assertEquals(1, reads)
  }

  @Test fun aProviderThatCannotAnswerIsReportedNotFatal() {
    assertEquals(OmniremoteDeviceDirectory.State.Unavailable("OmniRemote no está instalado."),
      OmniremoteDeviceDirectory({ throw OmniremoteAdapter.DiscoveryFailure("OmniRemote no está instalado.") }).read())
    assertEquals(OmniremoteDeviceDirectory.State.Unavailable("No pude consultar OmniRemote ahora."),
      OmniremoteDeviceDirectory({ error("timeout") }).read())
    // Failing aliases never hide the devices.
    val state = OmniremoteDeviceDirectory({ listOf(tv) }, { error("disk") }).read()
    assertEquals(listOf("omniremote:2"), (state as OmniremoteDeviceDirectory.State.Ready).devices.map { it.id })
  }

  @Test fun anEmptyCatalogueIsReadyWithNoDevices() {
    assertEquals(OmniremoteDeviceDirectory.State.Ready(emptyList()), OmniremoteDeviceDirectory({ emptyList() }).read())
  }
}
