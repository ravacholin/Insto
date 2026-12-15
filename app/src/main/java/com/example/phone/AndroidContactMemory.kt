package com.example.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import java.io.File

/** The remembered contacts' store, behind an interface for the backup and tests. */
interface ContactMemoryAccess {
  fun read(): ContactMemory.Book
  fun write(book: ContactMemory.Book)
  /** [book] without the entries whose contact or number is no longer in the agenda (restore). Without access, as is. */
  fun revalidate(book: ContactMemory.Book): ContactMemory.Book = book
}

/**
 * The Android side of [ContactMemory] (1.40.0): the file in `noBackupFilesDir`, the agenda queries that check a
 * number before it is used, and the entries made from a choice or a nickname order. Off the main thread.
 */
class AndroidContactMemoryAccess(context: Context) : ContactMemoryAccess {
  private val app = context.applicationContext
  private val file = File(app.noBackupFilesDir, CONTACT_MEMORY_FILE)

  override fun read(): ContactMemory.Book = synchronized(DurableFiles.lockFor(file)) {
    DurableFiles.readOrSetAside(file, ContactMemory.Book()) { ContactMemory.decode(it) }
  }

  override fun write(book: ContactMemory.Book) = synchronized(DurableFiles.lockFor(file)) {
    DurableFiles.writeAtomically(file, ContactMemory.encode(book))
  }

  fun update(change: (ContactMemory.Book) -> ContactMemory.Book) = synchronized(DurableFiles.lockFor(file)) {
    write(change(DurableFiles.readForUpdate(file, ContactMemory.Book()) { ContactMemory.decode(it) }))
  }

  private fun canRead() = app.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

  /** The numbers the contact has now; empty when it is gone. */
  fun numbersOf(contactId: Long): List<ContactMemory.AgendaNumber> = runCatching {
    app.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.NUMBER, Phone.NORMALIZED_NUMBER),
      "${Phone.CONTACT_ID} = ?", arrayOf(contactId.toString()), null)?.use { c ->
      buildList { while (c.moveToNext()) c.getString(0)?.let { add(ContactMemory.AgendaNumber(it, c.getString(1))) } }
    } ?: emptyList()
  }.getOrDefault(emptyList())

  override fun revalidate(book: ContactMemory.Book): ContactMemory.Book =
    if (!canRead()) book else ContactMemory.Book(book.entries.filter { ContactMemory.stillValid(it, numbersOf(it.contactId)) })

  /** What a name means now: a checked entry, a discarded one (with its notice), or nothing. */
  sealed interface Lookup {
    data class Found(val entry: ContactMemory.Entry) : Lookup
    data class Discarded(val notice: String) : Lookup
  }

  fun lookup(name: String): Lookup? {
    if (!canRead()) return null
    val entry = read().find(name) ?: return null
    if (skipNext == entry.key && entry.kind == ContactMemory.Kind.CHOICE) { skipNext = null; return null }
    if (ContactMemory.stillValid(entry, numbersOf(entry.contactId))) return Lookup.Found(entry)
    update { it.forget(entry.key, entry.kind) }
    LocalCounters.add(LocalCounters.Key.CONTACT_DISCARDED)
    return Lookup.Discarded(ContactMemory.discarded(entry))
  }

  /** The entry for [option], chosen for [key]: its number as the agenda has it and in E.164. Null when it cannot be told. */
  fun entryFor(key: String, kind: ContactMemory.Kind, option: ContactOption, label: String = key): ContactMemory.Entry? {
    val id = option.contactId ?: return null
    val chosen = PhoneNumbers.canonical(option.number) ?: return null
    val match = numbersOf(id).firstOrNull { n ->
      PhoneNumbers.canonical(n.raw) == chosen ||
        PhoneNumbers.canonical(ContactNumbers.forWhatsApp(app, n.raw, n.normalized)) == chosen
    } ?: return null
    val local = PhoneNumbers.canonical(match.raw) ?: return null
    val e164 = PhoneNumbers.canonical(ContactNumbers.forWhatsApp(app, match.raw, match.normalized))?.takeIf { it.startsWith("+") }
    return ContactMemory.Entry(ContactMemory.keyOf(key), kind, id, option.name, local, e164, label.trim(), System.currentTimeMillis())
  }

  /** «Juan» → the contact chosen among several. Replaces the previous choice for the same name. */
  fun rememberChoice(query: String, option: ContactOption): Boolean {
    val entry = entryFor(query, ContactMemory.Kind.CHOICE, option) ?: return false
    if (entry.key.isEmpty()) return false
    update { it.remember(entry) }
    LocalCounters.add(LocalCounters.Key.CONTACT_REMEMBERED)
    return true
  }

  fun saveNickname(nickname: String, option: ContactOption): ContactMemory.Entry? {
    val entry = entryFor(nickname, ContactMemory.Kind.NICKNAME, option, nickname) ?: return null
    if (entry.key.isEmpty()) return null
    update { it.remember(entry) }
    LocalCounters.add(LocalCounters.Key.CONTACT_REMEMBERED)
    return entry
  }

  companion object {
    const val CONTACT_MEMORY_FILE = "contact-memory.json"

    /** «Otro Juan»: the next lookup of this name skips the remembered choice once, so the agenda's options show. */
    @Volatile internal var skipNext: String? = null
  }
}
