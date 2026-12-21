plugins {
    alias(libs.plugins.android.application)
}

val curtainApiUrl = providers.gradleProperty("curtainApiUrl").orElse("http://10.0.2.2:8080")

android {
    namespace = "com.kk.ai_image_generator_app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.kk.ai_image_generator_app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "CURTAIN_API_URL", "\"${curtainApiUrl.get()}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

abstract class MermaidAssets : DefaultTask() {
    @get:InputFiles
    abstract val archive: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:javax.inject.Inject
    abstract val archives: ArchiveOperations

    @get:javax.inject.Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun extract() {
        files.sync {
            from(archives.zipTree(archive.singleFile))
            include("META-INF/resources/webjars/mermaid/*/dist/mermaid.min.js")
            include("META-INF/resources/webjars/mermaid/*/LICENSE")
            eachFile { path = "chat-diagrams/" + name }
            includeEmptyDirs = false
            into(output)
        }
    }
}

val mermaidAssets = configurations.create("mermaidAssets")
val mermaidVersion = "11.17.2"
val prepareMermaid = tasks.register<MermaidAssets>("prepareMermaid") {
    archive.from(mermaidAssets)
    output.set(layout.buildDirectory.dir("generated/chat-assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareMermaid, MermaidAssets::output)
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:ext-latex:4.6.2")
    mermaidAssets("org.webjars.npm:mermaid:$mermaidVersion") { isTransitive = false }
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
