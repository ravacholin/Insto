// Used by scripts/test.sh when Maven Central answers 403/429 (cloud sessions, proxies): resolves through Google's
// mirror of Maven Central first. Not used by CI and does not change the build.
val mirror = "https://maven-central.storage-download.googleapis.com/maven2/"
fun RepositoryHandler.mirrorFirst() {
  val repo = maven(mirror) { name = "CentralMirror" }
  remove(repo)
  addFirst(repo)
}
settingsEvaluated {
  pluginManagement.repositories.mirrorFirst()
  dependencyResolutionManagement.repositories.mirrorFirst()
}
// Robolectric downloads its android-all jars from Maven Central at test time: same mirror.
allprojects {
  tasks.withType<Test>().configureEach { systemProperty("robolectric.dependency.repo.url", mirror) }
}
