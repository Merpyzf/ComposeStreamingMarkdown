plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(project(":markdown-core"))

    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
}
