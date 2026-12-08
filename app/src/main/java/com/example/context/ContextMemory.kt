package com.example.context

import org.json.JSONArray
import org.json.JSONObject

/**
 * Insto Context's memory (1.47.0), the pure part: small, structured and selective. It keeps entities, never the
 * conversation, the shared text or the image they came from. Budgets: [MAX_EPISODIC] entities for
 * [EPISODIC_DAYS] days, [MAX_DELIBERATE] the person kept on purpose; an entity in a saved place is a reference to it.
 */
object ContextMemoryPolicy {
  const val EPISODIC_DAYS = 7
  const val MAX_EPISODIC = 40
  const val MAX_DELIBERATE = 60
  private const val DAY = 86_400_000L

  /**
   * What may be kept without a tap of «Conservar»: addresses, events, dates and links. A phone (a person's) is kept
   * only on purpose; anything from sensitive content, never.
   */
  fun episodic(entity: ContextEntity): Boolean =
    entity.type in setOf(EntityType.ADDRESS, EntityType.EVENT, EntityType.DATE, EntityType.LINK) && entity.confidence >= 0.6

  fun keepable(entity: ContextEntity): Boolean = entity.type != EntityType.TIME

  /**
   * Adds [entity] at [tier]: one copy per identity (the higher tier and the newest data win), expired ones out, the
   * budgets kept (the oldest goes first).
   */
  fun add(list: List<ContextEntity>, entity: ContextEntity, tier: Tier, now: Long): List<ContextEntity> {
    if (tier == Tier.IMMEDIATE || !keepable(entity)) return prune(list, now)
    val existing = list.firstOrNull { it.identity == entity.identity }
    val finalTier = if (existing?.tier == Tier.DELIBERATE) Tier.DELIBERATE else tier
    val kept = entity.copy(tier = finalTier, expiresAt = if (finalTier == Tier.DELIBERATE) null else now + EPISODIC_DAYS * DAY,
      at = existing?.at?.coerceAtMost(entity.at) ?: entity.at)
    return prune(list.filter { it.identity != entity.identity } + kept, now)
  }

  fun prune(list: List<ContextEntity>, now: Long): List<ContextEntity> {
    val live = list.filter { !it.expired(now) && it.tier != Tier.IMMEDIATE }
    val deliberate = live.filter { it.tier == Tier.DELIBERATE }.sortedByDescending { it.at }.take(MAX_DELIBERATE)
    val episodic = live.filter { it.tier == Tier.EPISODIC }.sortedByDescending { it.at }.take(MAX_EPISODIC)
    return (deliberate + episodic).sortedByDescending { it.at }
  }

  /** The person's correction: the value changes, it becomes [Provenance.PROVIDED] and fully trusted. */
  fun correct(entity: ContextEntity, value: String, now: Long): ContextEntity? {
    val clean = value.trim().replace(Regex("\\s+"), " ")
    val corrected = when (entity.type) {
      EntityType.PHONE -> entity.copy(value = clean.filter { it.isDigit() || it == '+' })
      EntityType.LINK -> entity.copy(value = clean)
      EntityType.EVENT -> entity.copy(name = clean.take(ContextEntities.MAX_NAME))
      else -> entity.copy(value = clean)
    }.copy(provenance = Provenance.PROVIDED, confidence = 1.0, origin = EntityOrigin.CORRECTED)
    return corrected.takeIf { ContextEntities.valid(it, now) || it.type == EntityType.EVENT && it.name?.isNotBlank() == true }
  }

  fun encode(list: List<ContextEntity>): String = JSONObject().put("v", 1).put("entities", JSONArray(list.map { e ->
    JSONObject().put("id", e.id).put("type", e.type.name).put("value", e.value).put("name", e.name).put("begin", e.begin).put("end", e.end)
      .put("origin", e.origin.name).put("provenance", e.provenance.name).put("at", e.at).put("confidence", e.confidence)
      .put("tier", e.tier.name).put("expiresAt", e.expiresAt).put("ref", e.sourceRef)
  })).toString()

  /** A damaged file reads as empty; an entity that no longer validates is dropped. */
  fun decode(text: String?, now: Long): List<ContextEntity> {
    if (text.isNullOrBlank()) return emptyList()
    return runCatching {
      val array = JSONObject(text).getJSONArray("entities")
      (0 until array.length()).mapNotNull { i ->
        runCatching {
          val o = array.getJSONObject(i)
          ContextEntity(o.getString("id").take(32), EntityType.of(o.getString("type"))!!, o.getString("value"),
            o.optString("name").takeIf { o.has("name") && it.isNotBlank() }, o.optLong("begin").takeIf { o.has("begin") },
            o.optLong("end").takeIf { o.has("end") }, EntityOrigin.of(o.getString("origin"))!!, Provenance.of(o.getString("provenance"))!!,
            o.getLong("at"), o.getDouble("confidence"), Tier.of(o.getString("tier"))!!, o.optLong("expiresAt").takeIf { o.has("expiresAt") },
            o.optString("ref").takeIf { o.has("ref") && it.isNotBlank() })
        }.getOrNull()?.takeIf { it.tier != Tier.IMMEDIATE && (ContextEntities.valid(it, now) || it.type == EntityType.EVENT) }
      }.let { prune(it, now) }
    }.getOrDefault(emptyList())
  }
}

/**
 * The immediate context (1.47.0): what was shown in the last minutes, only in memory, never persisted nor sent
 * whole to a model. Like [com.example.phone.OperationalContext], it ends after [TTL_MILLIS] or when the person
 * removes it; a process-wide holder so it outlives one panel ([shared]).
 */
class ContextSession(private val clock: () -> Long = System::currentTimeMillis) {
  private val entities = ArrayList<ContextEntity>()
  private var setAt = 0L

  @Synchronized fun put(found: List<ContextEntity>) {
    expire()
    found.forEach { e -> entities.removeAll { it.identity == e.identity }; entities += e.copy(tier = Tier.IMMEDIATE) }
    while (entities.size > MAX) entities.removeAt(0)
    setAt = clock()
  }

  @Synchronized fun all(): List<ContextEntity> { expire(); return entities.toList() }

  @Synchronized fun remove(id: String) { entities.removeAll { it.id == id } }

  @Synchronized fun replace(entity: ContextEntity) {
    val i = entities.indexOfFirst { it.id == entity.id }
    if (i >= 0) entities[i] = entity.copy(tier = Tier.IMMEDIATE)
  }

  /** A use keeps it alive: the next turns can refer to it again. */
  @Synchronized fun touch() { if (entities.isNotEmpty()) setAt = clock() }

  @Synchronized fun clear() { entities.clear(); setAt = 0L }

  @Synchronized fun isEmpty(): Boolean { expire(); return entities.isEmpty() }

  private fun expire() { if (entities.isNotEmpty() && clock() - setAt >= TTL_MILLIS) entities.clear() }

  companion object {
    const val TTL_MILLIS = 15 * 60_000L
    const val MAX = 16
    val shared = ContextSession()
  }
}
