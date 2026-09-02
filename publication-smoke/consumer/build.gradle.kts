plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

val publicationVersion = providers.environmentVariable("PUBLICATION_VERSION")
    .orElse("0.0.0-local")
val publicationGroup = "com.github.Merpyzf.ComposeStreamingMarkdown"

android {
    namespace = "com.zhijian.composestreamingmarkdown.publicationsmoke"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("$publicationGroup:markdown-core:${publicationVersion.get()}")
    implementation("$publicationGroup:markdown-parser-extensions:${publicationVersion.get()}")
    implementation("$publicationGroup:markdown-parser-jetbrains:${publicationVersion.get()}")
    implementation("$publicationGroup:markdown-parser-commonmark:${publicationVersion.get()}")
    implementation("$publicationGroup:markdown-compose:${publicationVersion.get()}")
    implementation("$publicationGroup:markdown-image-coil:${publicationVersion.get()}")
    implementation("$publicationGroup:markdown-math-katex:${publicationVersion.get()}")
}
