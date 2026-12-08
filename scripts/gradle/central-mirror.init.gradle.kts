// Used by scripts/test.sh when Maven Central answers 403/429 (cloud sessions, proxies): resolves through Google's
// mirror of Maven Central first. Not used by CI and does not change the build.
val mirror = "https://maven-central.storage-download.googleapis.com/maven2/"
fun RepositoryHandler.mirrorFirst(pluginPortal: Boolean = false) {
  // The mirror lacks some plugin artifacts (foojay-resolver) and a 429 from Central fails the build instead of
  // falling through to the plugin portal: for plugins, ask Google and then the portal right after the mirror
  // (the portal redirects Android plugin artifacts to Central, so Google goes first).
  if (pluginPortal) {
    val portal = gradlePluginPortal()
    remove(portal)
    addFirst(portal)
    val google = google { name = "GoogleFirst" }
    remove(google)
    addFirst(google)
  }
  val repo = maven(mirror) { name = "CentralMirror" }
  remove(repo)
  addFirst(repo)
}
// Settings plugins (foojay) resolve before settingsEvaluated: the mirror goes in before settings.gradle.kts runs too.
beforeSettings { pluginManagement.repositories.mirrorFirst(pluginPortal = true) }
settingsEvaluated {
  pluginManagement.repositories.mirrorFirst(pluginPortal = true)
  dependencyResolutionManagement.repositories.mirrorFirst()
}
// Robolectric downloads its android-all jars from Maven Central at test time: same mirror.
allprojects {
  tasks.withType<Test>().configureEach { systemProperty("robolectric.dependency.repo.url", mirror) }
}
