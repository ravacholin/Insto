// Used by scripts/test.sh in mirror mode (cloud sessions, or where Maven Central answers 403/429). Every Maven Central
// repository the build declares is pointed at Google's mirror of Maven Central, in the same place of the list and with
// the same content filters, so Gradle never asks Central (whose 429 fails the build instead of falling through).
// Google Maven and the Gradle Plugin Portal stay as declared: the mirror lacks the foojay plugin, which the portal has.
// Not used by CI or Android Studio, and it does not change the build.
val central = "https://repo.maven.apache.org/maven2"
val mirror = "https://maven-central.storage-download.googleapis.com/maven2/"
fun RepositoryHandler.centralThroughMirror() {
  withType(MavenArtifactRepository::class.java).configureEach {
    if (url.toString().trimEnd('/') == central) setUrl(mirror)
  }
}
// Registered before settings.gradle.kts runs, so it also covers the settings plugins (foojay) resolved inside it.
beforeSettings {
  pluginManagement.repositories.centralThroughMirror()
  dependencyResolutionManagement.repositories.centralThroughMirror()
}
// Robolectric downloads its android-all jars from Maven Central at test time: same mirror.
allprojects {
  tasks.withType<Test>().configureEach { systemProperty("robolectric.dependency.repo.url", mirror) }
}
