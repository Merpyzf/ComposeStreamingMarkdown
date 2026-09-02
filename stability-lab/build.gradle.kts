plugins {
    application
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("com.zhijian.composestreamingmarkdown.stability.StabilityLabMainKt")
}

dependencies {
    implementation(project(":markdown-core"))
    implementation(project(":markdown-parser-jetbrains"))
    implementation(project(":markdown-parser-commonmark"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnit()
}

tasks.register<JavaExec>("verifyQuick") {
    group = "verification"
    description = "Runs the committed stability corpus and 1,000 deterministic high-risk variants."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set(application.mainClass)
    args("verify", "--profile", "quick")
    maxHeapSize = "256m"
}
