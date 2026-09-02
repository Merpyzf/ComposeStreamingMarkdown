plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.zhijian.composestreamingmarkdown.image.coil"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// Coil 3.6.0 declares a newer Kotlin stdlib than this repository's compiler. Its Android
// bytecode remains compatible; pin only the stdlib inside this optional adapter so the core
// repository does not require a toolchain-wide migration.
configurations.configureEach {
    resolutionStrategy.force(
        "org.jetbrains.kotlin:kotlin-stdlib:2.2.10",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.2.10",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.2.10",
    )
}

dependencies {
    api(project(":markdown-compose"))
    api(libs.coil.core)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.coil.compose.core)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.svg)

    testImplementation(libs.junit)

    constraints {
        api("org.jetbrains.kotlin:kotlin-stdlib:2.2.10") {
            version { strictly("2.2.10") }
            because("Coil 3.6 bytecode is compatible, but this repository compiles with Kotlin 2.2.10")
        }
    }
}
