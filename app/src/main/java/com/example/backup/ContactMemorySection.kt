package com.example.backup

import com.example.phone.ContactMemory
import com.example.phone.ContactMemoryAccess
import org.json.JSONObject

/**
 * «Apodos y contactos elegidos» (1.40.0). On restore every entry is checked against this phone's agenda
 * ([ContactMemoryAccess.revalidate]): a contact that is not here, or whose number changed, is dropped and counted in the
 * notice. An old number is never kept.
 */
class ContactMemorySection(private val access: ContactMemoryAccess) : BackupSection {
  override val category = BackupCategory.CONTACTS

  override suspend fun export(): JSONObject? = access.read().takeIf { it.entries.isNotEmpty() }
    ?.let { JSONObject(ContactMemory.encode(it)) }

  override suspend fun describeCurrent(): String? = describe(access.read())

  override fun validate(json: JSONObject) = CategorySummary(describe(decode(json)) ?: "Sin apodos ni contactos elegidos")

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = decode(json)
    val checked = access.revalidate(incoming)
    val dropped = incoming.entries.size - checked.entries.size
    val replace = mode == RestoreMode.REPLACE
    return object : PreparedChange {
      override val changes = listOf("Se restauran ${describe(checked) ?: "los apodos"}.")
      override val warnings = if (replace) listOf("Se reemplazan los apodos y contactos elegidos de este teléfono.") else emptyList()
      override val attention = if (dropped > 0) mutableListOf("$dropped ${if (dropped == 1) "apodo o contacto no coincide" else "apodos o contactos no coinciden"} " +
        "con la agenda de este teléfono y no se restaura${if (dropped == 1) "" else "n"}.") else mutableListOf()
      override suspend fun snapshot(): Restorable {
        val before = access.read()
        return Restorable { access.write(before) }
      }
      override suspend fun commit() = access.write(
        if (replace) checked else checked.entries.reversed().fold(access.read()) { book, e -> book.remember(e) })
    }
  }

  companion object {
    fun decode(json: JSONObject): ContactMemory.Book =
      runCatching { ContactMemory.decode(json.toString()) }.getOrElse { throw IllegalArgumentException("Apodos inválidos en el respaldo.") }

    private fun describe(book: ContactMemory.Book): String? {
      val nicknames = book.entries.count { it.kind == ContactMemory.Kind.NICKNAME }
      val chosen = book.entries.size - nicknames
      return listOfNotNull(nicknames.takeIf { it > 0 }?.let { "$it ${if (it == 1) "apodo" else "apodos"}" },
        chosen.takeIf { it > 0 }?.let { "$it ${if (it == 1) "contacto elegido" else "contactos elegidos"}" })
        .joinToString(" y ").ifEmpty { null }
    }
  }
}
