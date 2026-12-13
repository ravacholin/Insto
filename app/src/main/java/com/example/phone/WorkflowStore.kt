package com.example.phone

import android.content.Context
import androidx.core.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** [name] separates the panel's workflow from a routine Instinct runs in the background. */
class WorkflowStore(context: Context, name: String = "phone-workflow.json") {
  private val file = File(context.noBackupFilesDir, name)
  private val atomic = AtomicFile(file)
  private val lock = DurableFiles.lockFor(file)

  fun read(): WorkflowSnapshot? = synchronized(lock) {
    try {
      val json = JSONObject(atomic.openRead().bufferedReader().use { it.readText() })
      val list = json.getJSONArray("steps")
      require(list.length() in 1..10)
      val steps = (0 until list.length()).map { i ->
        val step = list.getJSONObject(i)
        WorkflowStep(PhoneCommandCodec.decode(step.getJSONObject("command")),
          StepStatus.valueOf(step.getString("status")), step.optString("message"))
      }
      val cursor = json.getInt("cursor")
      require(cursor in 0..steps.size)
      WorkflowSnapshot(json.getString("id"), steps, cursor, json.getBoolean("confirmed"), json.getBoolean("cancelled"))
    } catch (missing: FileNotFoundException) {
      if (file.exists() || File(file.path + ".bak").exists()) throw unreadable(missing)
      null
    } catch (error: Exception) {
      throw unreadable(error)
    }
  }

  fun write(snapshot: WorkflowSnapshot?) = synchronized(lock) {
    if (snapshot == null) {
      atomic.delete()
      if (file.exists() || File(file.path + ".bak").exists()) throw IOException("No se pudo borrar la secuencia")
      return@synchronized
    }
    val steps = snapshot.steps.map { step ->
      JSONObject().put("command", PhoneCommandCodec.encode(step.command)).put("status", step.status.name)
        .put("message", step.message)
    }
    val json = JSONObject().put("id", snapshot.id).put("cursor", snapshot.cursor).put("confirmed", snapshot.confirmed)
      .put("cancelled", snapshot.cancelled).put("steps", JSONArray(steps))
    // A previous logical version may put a dispatched step back in PENDING. Recover only the atomic commit.
    DurableFiles.commit(file, json.toString().toByteArray(Charsets.UTF_8))
  }

  private fun unreadable(cause: Exception) = IllegalStateException(
    "No se pudo recuperar el pedido anterior. No se ejecutó ningún paso.", cause,
  )
}
