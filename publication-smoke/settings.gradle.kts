pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val localRepository = providers.environmentVariable("LOCAL_MAVEN_REPOSITORY")
            .orElse("${System.getProperty("user.home")}/.m2/repository")
        maven {
            name = "candidatePublication"
            url = uri(localRepository.get())
            content {
                includeGroup("com.github.Merpyzf.ComposeStreamingMarkdown")
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "ComposeStreamingMarkdownPublicationSmoke"
include(":consumer")
