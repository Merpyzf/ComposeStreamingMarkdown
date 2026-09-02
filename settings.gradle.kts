pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "ComposeStreamingMarkdown"
include(":app")
include(":markdown-core")
include(":markdown-parser-jetbrains")
include(":markdown-parser-commonmark")
include(":markdown-parser-extensions")
include(":markdown-compose")
include(":markdown-image-coil")
include(":markdown-math-katex")
include(":macrobenchmark")
include(":stability-lab")
