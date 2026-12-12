plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

// Test classes that need Robolectric (an Android sandbox per JVM): the slow part of the suite.
val robolectricTestClasses: List<String> =
  fileTree("src/test/java") { include("**/*.kt") }
    .filter { file -> file.readText().let { "RobolectricTestRunner" in it || "AndroidJUnit4" in it } }
    .map { file -> file.relativeTo(file("src/test/java")).invariantSeparatorsPath.removeSuffix(".kt") }

// A small allowlist of Android flows with explicit fixtures. The rest of Robolectric remains advisory.
// 1.71.0: the critical flows of voice, the hand-off to the agent, the keyboard, timers and stopwatches block too
// (owner's request); each was run together and on its own before being promoted. See docs/TESTING.md.
val criticalAndroidTestClasses = setOf(
  "com/example/LocalTranscriptionFallbackFlowTest",
  "com/example/PanelHistoryFlowTest",
  // Voice: Gemini Live, Transcribe 1, the early interpretation and a doubtful transcript.
  "com/example/GeminiLiveTranscriptionFlowTest",
  "com/example/GeminiTranscriptionFlowTest",
  "com/example/EarlyTranscriptionFlowTest",
  "com/example/DoubtfulTranscriptionFlowTest",
  // Hand-off to the agent: what a voice request sends, and what the outbox keeps on the phone.
  "com/example/VoiceToAgentFlowTest",
  "com/example/phone/DotSlackPersistenceFlowTest",
  // Keyboard: the hold-to-talk key and a typed request.
  "com/example/HotkeyHoldTrackerTest",
  "com/example/TextDispatchIntegrationTest",
  // Timers and stopwatches: the alarm's volume and their ongoing notifications.
  "com/example/clock/TimerAlarmVolumeTest",
  "com/example/phone/LiveUpdateNotificationTest",
  // 2026-12 audit, stage 1: the pill's timer, stopwatch, microphone and hand-off to Inicio; cancelling a request in
  // flight; and multi-step plans, which failed in main only because the test's executor hook lost the reservation.
  // Each ran alone and the five together twice (--rerun) before being promoted. See docs/TESTING.md.
  "com/example/PillCriticalFlowsTest",
  "com/example/ui/AssistantSessionFlowTest",
  "com/example/FloatingSessionTest",
  "com/example/FloatingSessionIsolationTest",
  "com/example/InstinctPlanFlowTest",
)
val advisoryTestClasses: List<String> = (robolectricTestClasses - criticalAndroidTestClasses) + listOf(
  "com/example/TestMainDispatcherRuleTest",
  "com/example/NoBlockingCallsInProductionTest",
  "com/example/AndroidRegexSyntaxTest",
)

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.pingassist.qvrtkm"
    minSdk = 33
    targetSdk = 36
    versionCode = 109
    versionName = "1.77.0"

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
    }
    debug {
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
  testImplementation(libs.org.json)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
