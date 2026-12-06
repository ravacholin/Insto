package com.example.phone

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone

/**
 * Android contacts whose name matches [name], at most 100 scanned. The flag says more remained.
 * [forWhatsApp]: each number in international form ([ContactNumbers.forWhatsApp], 1.38.1); calls keep the saved one.
 */
internal fun Context.findPhoneContacts(name: String, forWhatsApp: Boolean = false): Pair<List<ContactOption>, Boolean> {
  val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(name))
  val columns = if (forWhatsApp) arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.CONTACT_ID, Phone.NORMALIZED_NUMBER)
    else arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.CONTACT_ID)
  return contentResolver.query(uri, columns, null, null, Phone.DISPLAY_NAME + " ASC")?.use { cursor ->
    val idColumn = cursor.getColumnIndex(Phone.CONTACT_ID)
    val normalizedColumn = if (forWhatsApp) cursor.getColumnIndex(Phone.NORMALIZED_NUMBER) else -1
    val values = buildList {
      var scanned = 0
      while (scanned < 100 && cursor.moveToNext()) {
        scanned++
        val label = cursor.getString(0)
        val number = cursor.getString(1)
        if (label.isNullOrBlank() || number.isNullOrBlank()) continue
        val id = idColumn.takeIf { it >= 0 }?.let { runCatching { cursor.getLong(it) }.getOrNull() }
        add(ContactOption(label, if (forWhatsApp) ContactNumbers.forWhatsApp(this@findPhoneContacts, number,
          if (normalizedColumn >= 0) cursor.getString(normalizedColumn) else null) else number, id))
      }
    }
    values to cursor.moveToNext()
  } ?: (emptyList<ContactOption>() to false)
}
