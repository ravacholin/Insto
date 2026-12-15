// Macrobenchmark and Baseline Profile generation for :app (docs/RENDIMIENTO.md). Runs only on a connected phone or
// emulator (connectedBenchmarkAndroidTest); the JVM suites and CI never run it.
plugins {
  alias(libs.plugins.android.test)
}

android {
  namespace = "com.example.benchmark"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    minSdk = 33
    targetSdk = 36
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  buildTypes {
    create("benchmark") {
      isDebuggable = true
      signingConfig = getByName("debug").signingConfig
      matchingFallbacks += listOf("release")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  targetProjectPath = ":app"
  experimentalProperties["android.experimental.self-instrumenting"] = true
}

// Only the benchmark variant: measuring a debug build would measure the wrong app.
androidComponents {
  beforeVariants(selector().all()) { it.enable = it.buildType == "benchmark" }
}

dependencies {
  implementation(libs.androidx.test.ext.junit)
  implementation(libs.androidx.benchmark.macro.junit4)
  implementation(libs.androidx.test.uiautomator)
}
