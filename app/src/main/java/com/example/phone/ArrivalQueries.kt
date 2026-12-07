package com.example.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import java.io.File

/**
 * «Avisale a X que llego» on the phone (1.46.0): who X is (nicknames and remembered choices, then the agenda, with chips
 * when several match), where to (the place said, the last one used with X, X's address, or chips), the time to get
 * there ([RouteQueries.travel]: the fused location, one Routes query through its cache) and the draft. The answer is a
 * card to review: nothing is sent from here, and never a made-up time. Blocking: off the main thread.
 */
class ArrivalQueries(context: Context, private val clock: () -> Long = System::currentTimeMillis) {
  private val app = context.applicationContext
  private val routes = RouteQueries(app)
  private val settings = RouteSettings(app)
  private val memory = ArrivalMemory(File(app.noBackupFilesDir, ArrivalMemory.FILE))

  private data class Contact(val name: String, val number: String, val id: Long?)

  fun answer(command: PhoneCommand.Arrival): RouteQueries.Reply {
    val mode = command.mode ?: settings.mode()
    val contact = when (val found = contact(command)) {
      is Found.Failed -> return RouteQueries.Reply.Failed(found.message)
      is Found.Choose -> return RouteQueries.Reply.Answer(found.card)
      is Found.One -> found.contact
    }
    val resolved = command.copy(number = contact.number, shown = contact.name, contactId = contact.id, rememberContact = null)
    val first = contact.name.substringBefore(' ')
    if (command.withoutTime) return RouteQueries.Reply.Answer(card(resolved, contact, null, mode, ArrivalText.WITHOUT_TIME, null,
      "Sin hora: revisá el mensaje.", listOf(InfoAction.Run("Calcular la hora", resolved.copy(withoutTime = false)))))
    val address = contact.id?.let(routes::contactAddress)
    // The place said, then the last one used with the contact, then their address; otherwise the person chooses.
    val destination = (if (command.choose) null else command.destination ?: memory.destination(contact.name)
      ?: address?.let { "lo de ${command.contact}" })
      ?: return RouteQueries.Reply.Answer(destinations(resolved, contact, address != null))
    val ownPlace = destination == "lo de ${command.contact}" || destination == "lo de ${PhoneCommandParser.normalize(contact.name)}"
    val places = if (ownPlace && address != null) listOf(RouteQueries.Place("Lo de $first", address))
      else when (val found = routes.resolve(destination)) {
        is RouteQueries.Resolved.Failed -> return RouteQueries.Reply.Failed(found.message)
        is RouteQueries.Resolved.Places -> found.places
      }
    val withDestination = resolved.copy(destination = destination, choose = false)
    if (places.size > 1) return RouteQueries.Reply.Answer(InfoAnswer(InfoAnswer.Kind.TEXT, "¿A cuál ${RouteText.place(destination)}?", null,
      "Elegí el lugar.", rows = places.map { place ->
        InfoAnswer.Row(null, place.label, place.query.takeIf { it != place.label }, InfoAction.Run(place.label, withDestination.copy(destination = place.query)))
      }, spoken = "Encontré ${places.size} lugares. ¿Cuál?"))
    val place = places.single()
    // The choice is remembered for this contact, only on the phone.
    if (command.destination != null || command.choose) runCatching { memory.remember(contact.name, destination) }
    if (!routes.located()) return RouteQueries.Reply.Failed(NEEDS_LOCATION)
    LocalCounters.add(LocalCounters.Key.ARRIVAL_DRAFTED)
    val now = clock()
    return when (val travel = routes.travel(place, mode)) {
      is RouteQueries.Travel.Measured -> {
        val draft = ArrivalText.draft(travel.seconds, now, mode, travel.straight ?: travel.meters)
        RouteQueries.Reply.Answer(card(withDestination, contact, place, mode, draft,
          "${RouteText.distance(travel.meters)} · ${RouteText.arrival(now, ArrivalText.roundedMinutes(travel.seconds) * 60)}",
          "Revisá el mensaje antes de enviarlo.", emptyList(), source = "Google Routes"))
      }
      // Never a made-up time: the card says why and offers to send without one, or to try again.
      else -> {
        val why = when (travel) {
          RouteQueries.Travel.NoKey -> "Sin clave de Google Routes no puedo calcular la hora. Configurala en Ajustes › Cómo llegar."
          RouteQueries.Travel.NoOrigin -> "No pude saber dónde estás ahora."
          else -> "Google Routes no respondió."
        }
        RouteQueries.Reply.Answer(InfoAnswer(InfoAnswer.Kind.TEXT, label(contact, place, mode), null, why, spoken = why,
          actions = listOf(InfoAction.Run("Mandar sin hora", withDestination.copy(withoutTime = true)),
            InfoAction.Run("Reintentar", withDestination))))
      }
    }
  }

  private sealed interface Found {
    data class One(val contact: Contact) : Found
    data class Choose(val card: InfoAnswer) : Found
    data class Failed(val message: String) : Found
  }

  /** The contact by the same path as a WhatsApp message: a nickname or remembered choice, then the agenda. */
  private fun contact(command: PhoneCommand.Arrival): Found {
    val chosen = command.number
    if (chosen != null) {
      val name = command.shown ?: RouteText.place(command.contact)
      // Chosen among several: remembered for the next time, like any contact choice.
      command.rememberContact?.let { query -> runCatching { AndroidContactMemoryAccess(app).rememberChoice(query, ContactOption(name, chosen, command.contactId)) } }
      return Found.One(Contact(name, chosen, command.contactId))
    }
    if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
      return Found.Failed("No se habilitaron los contactos. Los necesito para avisarle a ${RouteText.place(command.contact)}.")
    val memory = AndroidContactMemoryAccess(app)
    var notice: String? = null
    when (val found = memory.lookup(command.contact)) {
      is AndroidContactMemoryAccess.Lookup.Found -> return Found.One(Contact(found.entry.name, found.entry.e164 ?: found.entry.local, found.entry.contactId))
      is AndroidContactMemoryAccess.Lookup.Discarded -> notice = found.notice
      null -> Unit
    }
    val (candidates, truncated) = app.findPhoneContacts(command.contact, forWhatsApp = true)
    val prefix = notice?.let { "$it " }.orEmpty()
    return when (val selection = ContactSelection.resolve(command.contact, candidates, truncated)) {
      is ContactResolution.Number -> {
        val option = candidates.firstOrNull { PhoneNumbers.canonical(it.number) == selection.value }
        Found.One(Contact(option?.name ?: RouteText.place(command.contact), selection.value, option?.contactId))
      }
      is ContactResolution.Choose -> Found.Choose(InfoAnswer(InfoAnswer.Kind.TEXT, "¿A qué ${RouteText.place(command.contact)}?", null,
        prefix + "Elegí el contacto; lo recuerdo para la próxima.", rows = selection.options.take(6).map { option ->
          InfoAnswer.Row(null, option.name, option.number, InfoAction.Run(option.name,
            command.copy(number = PhoneNumbers.canonical(option.number) ?: option.number, shown = option.name, contactId = option.contactId,
              rememberContact = command.contact)))
        }, spoken = "Hay varios contactos. ¿A cuál?"))
      ContactResolution.Refine -> Found.Failed(prefix + "Hay muchas coincidencias para ${command.contact}. Decí un nombre más completo.")
      ContactResolution.Missing -> Found.Failed(prefix + "No encontré a ${RouteText.place(command.contact)} en tus contactos con WhatsApp.")
    }
  }

  /** No destination said, none remembered, no address: «Casa», «Trabajo», «A lo de X» (with an address) and «Otro…». */
  private fun destinations(command: PhoneCommand.Arrival, contact: Contact, hasAddress: Boolean): InfoAnswer {
    val first = contact.name.substringBefore(' ')
    val base = command.copy(choose = false)
    val rows = listOfNotNull(
      InfoAnswer.Row(null, "Casa", action = InfoAction.Run("Casa", base.copy(destination = "casa"))),
      InfoAnswer.Row(null, "Trabajo", action = InfoAction.Run("Trabajo", base.copy(destination = "el trabajo"))),
      if (hasAddress) InfoAnswer.Row(null, "A lo de $first", action = InfoAction.Run("A lo de $first", base.copy(destination = "lo de ${command.contact}"))) else null,
    )
    return InfoAnswer(InfoAnswer.Kind.TEXT, "¿A dónde vas?", null, "Elegí el destino para avisarle a $first; lo recuerdo para la próxima.",
      rows = rows, spoken = "¿A dónde vas?",
      actions = listOf(InfoAction.Prefill("Otro…", "avisale a ${command.contact} que llego a ")))
  }

  private fun label(contact: Contact, place: RouteQueries.Place?, mode: TravelMode): String =
    listOfNotNull("Para ${contact.name}", place?.let { "a ${it.label}" }, RouteText.mode(mode)).joinToString(" · ")

  /** The card: who, where, how, the editable draft with «Enviar», «Cambiar destino» and the other modes. */
  private fun card(command: PhoneCommand.Arrival, contact: Contact, place: RouteQueries.Place?, mode: TravelMode, draft: String,
    caption: String?, spoken: String, extra: List<InfoAction>, source: String? = null): InfoAnswer =
    InfoAnswer(InfoAnswer.Kind.TEXT, label(contact, place, mode), null, caption,
      rows = if (command.withoutTime) emptyList() else TravelMode.entries.filter { it != mode }.map { other ->
        InfoAnswer.Row(null, RouteText.modeLabel(other), action = InfoAction.Run(RouteText.modeLabel(other), command.copy(mode = other)))
      },
      source = source, spoken = "$draft $spoken",
      actions = extra + InfoAction.Run("Cambiar destino", command.copy(choose = true, destination = null, withoutTime = false)),
      draft = draft, draftAction = InfoAction.SendDraft("Enviar", command.copy(mode = mode, message = null)))

  companion object {
    /** The text the panel's fix recognizes ([com.example.ui.PanelErrors]): the location permission, then the request again. */
    const val NEEDS_LOCATION = "Falta el permiso de ubicación para calcular cuándo llegás."
  }
}
