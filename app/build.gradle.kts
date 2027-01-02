import com.android.build.api.variant.BuildConfigField
import java.io.ByteArrayOutputStream

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

/** The short commit being built, or «desconocido» without Git. Read when a task needs it, never while configuring. */
abstract class ShortCommit : ValueSource<String, ValueSourceParameters.None> {
  @get:javax.inject.Inject abstract val exec: ExecOperations

  override fun obtain(): String = try {
    val out = ByteArrayOutputStream()
    val result = exec.exec {
      commandLine("git", "rev-parse", "--short=8", "HEAD")
      standardOutput = out
      errorOutput = ByteArrayOutputStream()
      isIgnoreExitValue = true
    }
    out.toString().trim().takeIf { result.exitValue == 0 && it.matches(Regex("[0-9a-f]{4,40}")) }
  } catch (_: Exception) { null } ?: "desconocido"
}

// Test classes that need Robolectric (an Android sandbox per JVM): the slow part of the suite.
val robolectricTestClasses: List<String> =
  fileTree("src/test/java") { include("**/*.kt") }
    .filter { file -> file.readText().let { "RobolectricTestRunner" in it || "AndroidJUnit4" in it } }
    .map { file -> file.relativeTo(file("src/test/java")).invariantSeparatorsPath.removeSuffix(".kt") }

// Keep the exceptions in one place. The verifier checks each entry against the test sources.
val testTiers = file("src/test/test-tiers.txt").readLines().filterNot { it.isBlank() || it.startsWith("#") }
val criticalAndroidTestClasses = testTiers.filter { it.startsWith("blocking ") }.map { it.substringAfter(' ') }
val advisoryTestClasses = (robolectricTestClasses - criticalAndroidTestClasses.toSet()) +
  testTiers.filter { it.startsWith("advisory ") }.map { it.substringAfter(' ') }

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.pingassist.qvrtkm"
    minSdk = 33
    targetSdk = 36
    versionCode = 164
    versionName = "1.124.0"
    // Fixed: a debug build is not recompiled for every commit. The distributable ones carry theirs (androidComponents below).
    buildConfigField("String", "COMMIT", "\"debug\"")

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
      // 64-bit phones only: Vosk, JNA and the VAD also bring armeabi-v7a, x86, x86_64, mips and armeabi. The owner's
      // phone is arm64-v8a (Centro de salud, «Procesador»); a 32-bit Android cannot install this build. «benchmark»
      // inherits this (initWith).
      ndk { abiFilters += "arm64-v8a" }
    }
    // Phase 2 (docs/RENDIMIENTO.md): the release build as Macrobenchmark measures it. Same R8 and resources as
    // release, profileable from the shell (src/benchmark/AndroidManifest.xml), signed with the debug key so it installs
    // on a test phone without the upload key. Never distributed: the release workflow builds assembleRelease only.
    // Its own id («….benchmark», named «Insto medición»): it installs beside the owner's Insto without touching it.
    create("benchmark") {
      initWith(getByName("release"))
      applicationIdSuffix = ".benchmark"
      signingConfig = signingConfigs.getByName("debugConfig")
      matchingFallbacks += listOf("release")
      isDebuggable = false
    }
    debug {
      // The phone's processor plus the emulators'.
      ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
      enableUnitTestCoverage = providers.gradleProperty("instoCoverage").isPresent
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  lint { baseline = file("lint-baseline.xml") }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    aidl = true
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        // Robolectric suites are CPU-bound and each fork is its own JVM, so singletons stay isolated per fork.
        it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
        // Gradle's default of 512 MB makes Robolectric sandboxes thrash the GC (and occasionally run out of memory).
        it.maxHeapSize = "2g"
        // Failures show up in the console with their cause, not only in the HTML report.
        it.testLogging {
          events("failed")
          exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
        // -PinstoTests=jvm runs only the plain JVM tests (seconds); -PinstoTests=robolectric only the Android ones.
        // -PinstoTests=blocking is the CI gate; -PinstoTests=advisory the rest (see advisoryTestClasses).
        fun classes(names: List<String>) = names.flatMap { name -> listOf("$name.class", "$name$*.class") }
        when (val set = providers.gradleProperty("instoTests").orNull) {
          null, "all" -> Unit
          "jvm" -> it.exclude(classes(robolectricTestClasses))
          "robolectric" -> it.include(classes(robolectricTestClasses))
          "blocking" -> it.exclude(classes(advisoryTestClasses))
          "advisory" -> it.include(classes(advisoryTestClasses))
          else -> throw GradleException("instoTests must be all, jvm, robolectric, blocking or advisory, not '$set'")
        }
        // Real providers require a separate, explicit evaluation. Never count a skipped network call as a test.
        if (providers.environmentVariable("INSTO_GEMINI_LIVE").orNull != "1") {
          it.filter.excludeTestsMatching("com.example.phone.GeminiCorpusTest.liveProviderEvaluationIsExplicitAndDoesNotExecuteCommands")
        }
        if (providers.environmentVariable("INSTO_RADAR_LIVE").orNull != "1") {
          it.filter.excludeTestsMatching("com.example.phone.nowcast.RadarRealImagesTest.theRealSiteOnlyWhenItIsAskedFor")
        }
        // scripts/test.sh changed: a changed file without a test of its own is not an error.
        if (providers.gradleProperty("instoLenientFilter").isPresent) it.filter.isFailOnNoMatchingTests = false
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

androidComponents {
  onVariants(selector().all()) { variant ->
    if (variant.buildType != "debug") variant.buildConfigFields?.put("COMMIT",
      providers.of(ShortCommit::class) {}.map { BuildConfigField("String", "\"$it\"", null) })
  }
}

dependencies {
  implementation(files("libs/android-vad-webrtc-2.0.10.aar"))
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.core.splashscreen)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.profileinstaller)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.okhttp)
  implementation(libs.play.services.location)
  implementation(libs.androidx.fragment)
  implementation(libs.gson)
  implementation(libs.unifiedpush.connector)
  implementation(libs.tink)
  // «Callar alarma con la voz» (1.25.0): on-device keyword recognition. The Spanish model is downloaded, not bundled.
  implementation(libs.vosk.android) { artifact { type = "aar" } }
  implementation(libs.jna) { artifact { type = "aar" } }
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.test.ext.junit)
  testImplementation(libs.junit)
  // HTTP/2 over local sockets (ConnectionFreshnessTest).
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.org.json)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
