package com.example.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

internal class EverydayActionExecutor(private val context: Context) {
  fun execute(command: PhoneCommand): PhoneActionResult {
    val places = SavedPlacesRepository(context)
    if (command is PhoneCommand.SavePlace) {
      places.save(command.alias, command.address)
      return PhoneActionResult("Guardé la dirección de ${command.alias} para tus próximos pedidos.")
    }
    val resolved = when (command) {
      is PhoneCommand.Navigate -> {
        val alias = PhoneCommandParser.normalize(command.destination).removePrefix("mi ").removePrefix("el ")
        if (alias in listOf("casa", "trabajo")) {
          val address = places.address(alias) ?: return PhoneActionResult(
            "Todavía no tengo la dirección de $alias. Decime: guardá mi $alias en, seguido de la dirección completa.", outcome = PhoneActionOutcome.REJECTED)
          command.copy(destination = address)
        } else command
      }
      is PhoneCommand.Dial -> {
        val number = PhoneNumbers.canonical(command.target)
        if (number != null) command.copy(target = number)
        else {
          if (command.target.firstOrNull()?.let { it.isDigit() || it in "+*#(" } == true) {
            return PhoneActionResult("Indicá un número completo sin extensiones ni códigos especiales.", outcome = PhoneActionOutcome.REJECTED)
          }
          if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return PhoneActionResult("Permití el acceso a tus contactos para buscar ese nombre, o indicá el número.",
              needsContacts = true, outcome = PhoneActionOutcome.NEEDS_INPUT)
          }
          // A nickname or a remembered choice (1.40.0): always confirmed, with the full name and the number.
          var notice: String? = null
          when (val remembered = AndroidContactMemoryAccess(context).lookup(command.target)) {
            is AndroidContactMemoryAccess.Lookup.Found -> {
              val entry = remembered.entry
              return PhoneActionResult("¿Llamo a ${ContactMemory.shown(entry, whatsapp = false)}?",
                confirmation = PhoneCommand.Dial(entry.local), outcome = PhoneActionOutcome.NEEDS_INPUT,
                rechoose = command.target.trim().takeIf { entry.kind == ContactMemory.Kind.CHOICE })
            }
            is AndroidContactMemoryAccess.Lookup.Discarded -> notice = remembered.notice
            null -> Unit
          }
          val (candidates, truncated) = context.findPhoneContacts(command.target)
          when (val selection = ContactSelection.resolve(command.target, candidates, truncated)) {
            is ContactResolution.Number -> if (notice == null) command.copy(target = selection.value) else return PhoneActionResult(
              "$notice ¿Llamo a ${candidates.firstOrNull { PhoneNumbers.canonical(it.number) == selection.value }?.name ?: command.target} (${selection.value})?",
              confirmation = command.copy(target = selection.value), outcome = PhoneActionOutcome.NEEDS_INPUT)
            is ContactResolution.Choose -> return PhoneActionResult(listOfNotNull(notice, "Elegí el contacto y número que querés llamar.").joinToString(" "), contactOptions = selection.options, outcome = PhoneActionOutcome.NEEDS_INPUT)
            ContactResolution.Refine -> return PhoneActionResult("Hay muchas coincidencias. Indicá un nombre más completo o el número.", outcome = PhoneActionOutcome.REJECTED)
            ContactResolution.Missing -> return PhoneActionResult(listOfNotNull(notice, "No encontré un número para ${command.target}. Podés indicar el número directamente.").joinToString(" "), outcome = PhoneActionOutcome.REJECTED)
          }
        }
      }
      else -> command
    }
    if (resolved is PhoneCommand.Navigate) navigate(resolved)?.let { return it }
    val spec = NativeIntentSpec.forCommand(resolved) ?: return PhoneActionResult("No pude preparar ese pedido del teléfono.", outcome = PhoneActionOutcome.REJECTED)
    val intent = Intent(spec.action).apply {
      setDataAndType(spec.dataUri?.let(Uri::parse), spec.mimeType)
      spec.stringExtras.forEach { (key, value) -> putExtra(key, value) }
      spec.longExtras.forEach { (key, value) -> putExtra(key, value) }
      setPackage(spec.preferredPackage)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (resolved is PhoneCommand.MusicSearch && resolved.app != null) {
      val app = resolved.app
      if (intent.resolveActivity(context.packageManager) != null) {
        try {
          context.startActivity(intent)
          return PhoneActionResult("Pedido de reproducción enviado a ${app.label}.", outcome = PhoneActionOutcome.HANDOFF)
        } catch (_: ActivityNotFoundException) {
          // The playback activity stopped being available.
        } catch (_: SecurityException) {
          // The playback activity is not accessible to this app.
        }
      }
      MediaControllerAdapter(context).playFromSearch(app, resolved.query)?.let { return it }
      val search = when (app) {
        MediaApp.SPOTIFY -> PhoneCommand.SpotifySearch(resolved.query)
        MediaApp.YOUTUBE -> PhoneCommand.YouTubeSearch(resolved.query)
      }
      val result = execute(search)
      return if (result.outcome == PhoneActionOutcome.HANDOFF) {
        result.copy(message = "Abrí la búsqueda en ${app.label}. Elegí qué reproducir.")
      } else result
    }
    if (spec.preferredPackage != null && intent.resolveActivity(context.packageManager) == null) {
      intent.setPackage(null) // Same search URL in a browser when the requested app is unavailable.
    }
    if (intent.resolveActivity(context.packageManager) == null) {
      return PhoneActionResult("No hay una aplicación compatible para completar este pedido.", outcome = PhoneActionOutcome.REJECTED)
    }
    context.startActivity(intent)
    val message = when (resolved) {
      is PhoneCommand.Dial -> "Número preparado en Teléfono. Tocá Llamar para iniciar la llamada."
      is PhoneCommand.CalendarEvent -> "Evento preparado. Revisá la fecha, duración y guardalo en Calendario."
      is PhoneCommand.Camera -> if (resolved.video) "Cámara abierta en modo video." else "Cámara abierta para sacar una foto."
      is PhoneCommand.YouTubeSearch -> "Búsqueda abierta en YouTube."
      is PhoneCommand.SpotifySearch -> "Búsqueda abierta en Spotify."
      is PhoneCommand.MusicSearch -> "Pedido de música enviado a la aplicación compatible."
      is PhoneCommand.Navigate -> "Ruta solicitada en Maps."
      else -> "Búsqueda abierta en Maps."
    }
    return PhoneActionResult(message, outcome = PhoneActionOutcome.HANDOFF)
  }

  /**
   * «Llevame» (1.45.0): navigation already started in Maps; without Maps, the generic `geo:` for any map app. Public
   * transport (no navigation mode) and anything else go on to the directions URL. Null: not handled here.
   */
  private fun navigate(command: PhoneCommand.Navigate): PhoneActionResult? {
    fun start(spec: NativeIntentSpec?, packageName: String?): Boolean {
      spec ?: return false
      val intent = Intent(spec.action, Uri.parse(spec.dataUri)).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      if (intent.resolveActivity(context.packageManager) == null) return false
      return runCatching { context.startActivity(intent) }.isSuccess
    }
    val mapsInstalled = runCatching { context.packageManager.getPackageInfo(NativeIntentSpec.MAPS_PACKAGE, 0) }.isSuccess
    if (mapsInstalled && start(NativeIntentSpec.navigation(command), NativeIntentSpec.MAPS_PACKAGE))
      return PhoneActionResult("Navegación iniciada en Maps.", outcome = PhoneActionOutcome.HANDOFF, launchedAppPackage = NativeIntentSpec.MAPS_PACKAGE)
    if (!mapsInstalled && start(NativeIntentSpec.geo(command.destination), null))
      return PhoneActionResult("Destino abierto en tu app de mapas.", outcome = PhoneActionOutcome.HANDOFF)
    return null
  }
}
