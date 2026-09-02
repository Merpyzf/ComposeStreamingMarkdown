import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

val jitPackGroup = "com.github.Merpyzf.ComposeStreamingMarkdown"
val jitPackVersion = providers.environmentVariable("VERSION").orElse("0.0.0-local")
val jvmPublicationModules = setOf(
    "markdown-core",
    "markdown-parser-extensions",
    "markdown-parser-jetbrains",
    "markdown-parser-commonmark",
)
val androidPublicationModules = setOf(
    "markdown-compose",
    "markdown-image-coil",
    "markdown-math-katex",
)
val publicationDescriptions = mapOf(
    "markdown-core" to "Streaming Markdown input, immutable document, diff, motion, and safety model.",
    "markdown-parser-extensions" to "Shared pure-Kotlin Markdown parsing extensions.",
    "markdown-parser-jetbrains" to "Append-aware JetBrains Markdown parser adapter.",
    "markdown-parser-commonmark" to "Explicit commonmark-java parser fallback.",
    "markdown-compose" to "Jetpack Compose renderer for streaming Markdown documents.",
    "markdown-image-coil" to "Optional policy-aware Coil image adapter.",
    "markdown-math-katex" to "Optional offline KaTeX math renderer.",
)

fun MavenPublication.configureComposeStreamingMarkdownPom(
    moduleName: String,
    moduleDescription: String,
) {
    pom {
        name.set(moduleName)
        description.set(moduleDescription)
        url.set("https://github.com/Merpyzf/ComposeStreamingMarkdown")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("repo")
            }
        }
        scm {
            connection.set("scm:git:https://github.com/Merpyzf/ComposeStreamingMarkdown.git")
            developerConnection.set("scm:git:ssh://git@github.com/Merpyzf/ComposeStreamingMarkdown.git")
            url.set("https://github.com/Merpyzf/ComposeStreamingMarkdown")
        }
    }
}

subprojects {
    val isJvmPublication = name in jvmPublicationModules
    val isAndroidPublication = name in androidPublicationModules
    if (!isJvmPublication && !isAndroidPublication) return@subprojects

    group = jitPackGroup
    version = jitPackVersion.get()
    pluginManager.apply("maven-publish")

    if (isJvmPublication) {
        pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            extensions.configure<KotlinJvmProjectExtension> {
                compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
            }
        }
        pluginManager.withPlugin("java-library") {
            extensions.configure<JavaPluginExtension> {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
                withSourcesJar()
            }
            extensions.configure<PublishingExtension> {
                publications.register<MavenPublication>("release") {
                    artifactId = project.name
                    from(project.components["java"])
                    configureComposeStreamingMarkdownPom(
                        moduleName = project.name,
                        moduleDescription = publicationDescriptions.getValue(project.name),
                    )
                }
            }
        }
    }

    if (isAndroidPublication) {
        pluginManager.withPlugin("com.android.library") {
            extensions.configure<LibraryExtension> {
                publishing {
                    singleVariant("release") {
                        withSourcesJar()
                    }
                }
            }
            extensions.configure<PublishingExtension> {
                val releasePublication = publications.register<MavenPublication>("release") {
                    artifactId = project.name
                    configureComposeStreamingMarkdownPom(
                        moduleName = project.name,
                        moduleDescription = publicationDescriptions.getValue(project.name),
                    )
                }
                project.afterEvaluate {
                    releasePublication.get().from(project.components["release"])
                }
            }
        }
    }
}
