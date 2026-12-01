package com.example.phone

import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class ConfiguredRoutine(val name: String, val commands: List<PhoneCommand>, val id: String = UUID.randomUUID().toString())

/** Explicitly imported templates only; never learns a routine from a casual request. */
class ConfiguredRoutineStore(private val file:File) {
  fun read(): List<ConfiguredRoutine> = synchronized(LOCK) {
    if (!file.exists()) return@synchronized emptyList()
    val text = file.readText()
    require(text.length <= MAX_ENCODED_LENGTH)
    val array = JSONArray(text)
    val routines = decode(array)
    if ((0 until array.length()).any { !array.getJSONObject(it).has("id") }) save(routines)
    routines
  }
  fun save(routines:List<ConfiguredRoutine>) = synchronized(LOCK) {
    val data=encode(routines)
    decode(data) // Validate every command before replacing the existing configuration.
    file.parentFile?.mkdirs()
    val temporary=File.createTempFile("insto-routines-",".tmp",file.absoluteFile.parentFile)
    try {
      FileOutputStream(temporary).use {it.write(data.toByteArray(Charsets.UTF_8));it.fd.sync()}
      check(temporary.renameTo(file)) {"No se pudieron guardar las rutinas"}
    } finally {temporary.delete()}
  }
  companion object {
    /**
     * One lock for every instance in the process (each caller builds its own store on the same file): a pin, an
     * import and a restore never interleave their read and write, so none overwrites another's change.
     */
    val LOCK = Any()
    private const val MAX_ENCODED_LENGTH = 65536 + 50 * 50

    fun decode(text:String):List<ConfiguredRoutine> {
      require(text.length <= MAX_ENCODED_LENGTH)
      return decode(JSONArray(text))
    }

    private fun decode(array: JSONArray): List<ConfiguredRoutine> {
      require(array.length() <= 50)
      val values=(0 until array.length()).map { index ->
        val o=array.getJSONObject(index)
        require(o.keys().asSequence().all { it in setOf("name", "commands", "id") })
        val name=o.get("name");require(name is String && name.isNotBlank() && name.length<=100)
        val commands=o.getJSONArray("commands");require(commands.length() in 1..10)
        val id = if (o.has("id")) o.getString("id").also { require(UUID.fromString(it).toString() == it) }
          else UUID.randomUUID().toString()
        ConfiguredRoutine(name,(0 until commands.length()).map {PhoneCommandCodec.decode(commands.getJSONObject(it))}.also { steps ->
          require(steps.none {it is PhoneCommand.Platform && it.action in setOf(PlatformAction.ROUTINE_RUN,PlatformAction.ROUTINE_IMPORT)}) {"No se admiten rutinas anidadas ni importaciones dentro de rutinas"}
          require(steps.none(WorkflowRunner::isWeatherQuery)) {"Las consultas al SMN no forman parte de rutinas"}
        }, id)
      }
      require(values.map {PhoneCommandParser.normalize(it.name)}.distinct().size==values.size) {"Nombres de rutina duplicados"}
      require(values.map { it.id }.distinct().size == values.size) { "Identidades de rutina duplicadas" }
      return values
    }
    fun encode(values:List<ConfiguredRoutine>, includeIds: Boolean = true):String = JSONArray(values.map {routine ->
      JSONObject().put("name",routine.name).put("commands",JSONArray(routine.commands.map(PhoneCommandCodec::encode)))
        .apply { if (includeIds) put("id", routine.id) }
    }).toString()
  }
}
