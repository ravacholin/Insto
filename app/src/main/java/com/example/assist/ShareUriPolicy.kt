package com.example.assist

/**
 * Which shared files [ShareToInstinctActivity] may forward to WhatsApp (1.58.0). The activity is exported: any app can
 * hand it a URI, and Insto can always read its own FileProvider (voice notes, Instinct screenshots, captures), so
 * checking Insto's own read permission proves nothing. Only `content://` URIs of another app pass; any authority of
 * Insto itself (`<package>` or `<package>.*`, or one Android lists for it) is refused, with or without a user prefix
 * (`10@authority`), whatever its case. Strings only, so the rule runs on the JVM.
 */
internal object ShareUriPolicy {
  fun allowed(scheme: String?, authority: String?, ownPackage: String, ownAuthorities: Collection<String> = emptyList()): Boolean {
    if (!scheme.equals("content", ignoreCase = true)) return false
    val host = authority?.substringAfterLast('@')?.trim()?.lowercase()?.takeIf(String::isNotEmpty) ?: return false
    val own = ownPackage.lowercase()
    if (host == own || host.startsWith("$own.")) return false
    return ownAuthorities.none { it.trim().lowercase() == host }
  }
}
