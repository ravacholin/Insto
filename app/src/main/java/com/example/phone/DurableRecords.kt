package com.example.phone

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.90.0: a JSON list whose records are read one by one, so that a damaged one is left out by itself and never takes
 * the healthy ones with it. The original file is copied aside before anything rewrites it ([DurableFiles.keepCopy]).
 */
internal class DurableRecords<T>(val healthy: List<T>, val damaged: List<Damaged>) {
  /** [id] is null when not even the record's id could be read. */
  class Damaged(val id: String?, val error: Throwable)

  companion object {
    /** Throws only when the list itself cannot be read. [limit]: the most records that are looked at. */
    fun <T> of(array: JSONArray, limit: Int = Int.MAX_VALUE, record: (JSONObject) -> T): DurableRecords<T> {
      val healthy = ArrayList<T>()
      val damaged = ArrayList<Damaged>()
      for (i in 0 until minOf(array.length(), limit)) runCatching { record(array.getJSONObject(i)) }
        .onSuccess { healthy += it }
        .onFailure { damaged += Damaged(((array.opt(i) as? JSONObject)?.opt("id") as? String)?.takeIf(String::isNotBlank), it) }
      return DurableRecords(healthy, damaged)
    }

    /** For showing: as [DurableFiles.readOrSetAside], and what was damaged is kept aside and noted once. */
    fun <T> read(file: File, decode: (String) -> DurableRecords<T>): List<T> {
      val read = DurableFiles.readOrSetAside(file, DurableRecords(emptyList(), emptyList()), decode)
      runCatching { read.keep(file) }
      return read.healthy
    }

    /**
     * Before a rewrite: as [DurableFiles.readForUpdate] (a read error throws). It throws too when the damaged original
     * could not be copied: the rewrite that follows would erase it.
     */
    fun <T> readForUpdate(file: File, decode: (String) -> DurableRecords<T>): List<T> {
      val read = DurableFiles.readForUpdate(file, DurableRecords(emptyList(), emptyList()), decode)
      read.keep(file)
      return read.healthy
    }
  }

  fun keep(file: File) { damaged.firstOrNull()?.let { DurableFiles.keepCopy(file, it.error) } }
}

/**
 * 1.90.0: the attachments of damaged sends, which no longer have a record to name them. A file is kept while the copy
 * of the list it was in is kept: by the damaged record's id, or, when no id could be read, by being older than that list
 * and belonging to none of its healthy records.
 */
internal class DamagedAttachments private constructor(private val lists: List<Kept>) {
  private class Kept(val damagedIds: List<String>, val healthyIds: List<String>, val unknown: Boolean, val writtenAt: Long)

  fun protects(attachment: File): Boolean = lists.any { list ->
    list.damagedIds.any(attachment.name::startsWith) ||
      list.unknown && attachment.lastModified() <= list.writtenAt && list.healthyIds.none(attachment.name::startsWith)
  }

  companion object {
    /** Reads the copies kept of [file]. One that is not a list says nothing about its attachments, as before. */
    fun <T> of(file: File, id: (T) -> String, decode: (String) -> DurableRecords<T>): DamagedAttachments =
      DamagedAttachments(DurableFiles.copiesOf(file).mapNotNull { copy ->
        // A copy that cannot be read right now protects every older file: nothing is deleted on a doubt.
        val text = try { copy.readText() } catch (_: java.io.IOException) { return@mapNotNull Kept(emptyList(), emptyList(), true, copy.lastModified()) }
        runCatching { decode(text) }.getOrNull()?.takeIf { it.damaged.isNotEmpty() }?.let { read ->
          Kept(read.damaged.mapNotNull { it.id }, read.healthy.map(id), read.damaged.any { it.id == null }, copy.lastModified())
        }
      })
  }
}
