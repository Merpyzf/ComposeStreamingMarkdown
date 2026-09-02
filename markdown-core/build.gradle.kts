import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)

    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {
        enabled.set(true)
    }
}

dependencies {
    api(libs.kotlinx.collections.immutable)
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnit()
}

tasks.register("checkKotlinAbi") {
    group = "verification"
    description = "Checks the public ABI baseline captured from HEAD 198cd5943b172de."
    dependsOn("checkLegacyAbi")
}

tasks.named("check") {
    dependsOn("checkKotlinAbi")
}
