plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(project(":markdown-core"))
    implementation(project(":markdown-parser-extensions"))
    implementation(libs.commonmark)
    implementation(libs.commonmark.autolink)
    implementation(libs.commonmark.gfm.strikethrough)
    implementation(libs.commonmark.gfm.tables)
    implementation(libs.commonmark.task.list.items)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(project(":markdown-parser-jetbrains"))
}

tasks.test {
    useJUnit()
}
