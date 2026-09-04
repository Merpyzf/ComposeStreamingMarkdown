plugins {
    alias(libs.plugins.android.test)
}

android {
    namespace = "com.zhijian.composestreamingmarkdown.macrobenchmark"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["androidx.benchmark.profiling.mode"] = "none"
    }

    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true

    buildTypes {
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
}

// The tested-APK configuration is owned by this com.android.test module, so it does not inherit
// the app module's resolution strategy. Keep it aligned with the repository Kotlin toolchain;
// otherwise Coil's multiplatform metadata introduces mutually strict stdlib constraints before
// the benchmark APK can be installed.
configurations.configureEach {
    resolutionStrategy.force(
        "org.jetbrains.kotlin:kotlin-stdlib:2.3.21",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.3.21",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.3.21",
    )
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.espresso.core)
    implementation(libs.androidx.junit)
    implementation(libs.androidx.uiautomator)
}
