package com.example.phone

import android.content.Context

/**
 * The registered Omniremote devices as the action picker and «Lo aprendido» show them (docs/APRENDIZAJE.md). It only
 * reads: the provider's own catalogue ([OmniremoteLocalProvider.discover], with its cache) and this profile's aliases.
 * It never sends an order. Call [read] off the main thread: the provider refuses the main thread.
 */
internal class OmniremoteDeviceDirectory(
  /** The registered devices; throws [OmniremoteAdapter.DiscoveryFailure] when Omniremote cannot answer. */
  private val list: () -> List<OmniremoteAdapter.Device>,
  private val aliases: () -> Map<String, List<String>> = { emptyMap() },
) {
  sealed interface State {
    data class Ready(val devices: List<TeachableActions.Device>) : State
    data class Unavailable(val reason: String) : State
  }

  fun read(): State = try {
    val names = runCatching(aliases).getOrDefault(emptyMap())
    State.Ready(list().filter { TeachableActions.DEVICE.matches(it.id) }.distinctBy { it.id }
      .map { TeachableActions.device(it, names[it.id].orEmpty()) }
      .sortedWith(compareBy({ it.name.lowercase() }, { it.id })))
  } catch (failure: OmniremoteAdapter.DiscoveryFailure) {
    State.Unavailable(failure.message ?: "OmniRemote no respondió.")
  } catch (_: Exception) {
    State.Unavailable("No pude consultar OmniRemote ahora.")
  }

  companion object {
    fun of(context: Context): OmniremoteDeviceDirectory {
      val app = context.applicationContext
      return OmniremoteDeviceDirectory({ InstinctDeviceCapabilities.omniremoteProvider.discover(app) },
        { OmniremoteAliases(app).read() })
    }
  }
}
