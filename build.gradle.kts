import com.android.build.gradle.LibraryExtension
import com.lagradost.cloudstream3.gradle.CloudstreamExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

buildscript {
    repositories {
        mavenCentral()
        google()
        maven("https://jitpack.io") { content { includeGroupByRegex("com[.]github[.].*") } }
    }
    dependencies {
        // The CloudStream plugin relies on AGP 8.7 APIs. Use D8 with Kotlin 2.3 metadata support.
        classpath("com.android.tools:r8:8.13.19")
        classpath("com.android.tools.build:gradle:8.7.3")
        classpath("com.github.recloudstream:gradle:-SNAPSHOT")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.0")
    }
}

subprojects {
    repositories {
        mavenCentral()
        google()
        maven("https://jitpack.io") { content { includeGroupByRegex("com[.]github[.].*") } }
    }
    apply(plugin = "com.android.library")
    apply(plugin = "kotlin-android")
    apply(plugin = "com.lagradost.cloudstream3.gradle")

    extensions.configure<CloudstreamExtension> {
        setRepo(System.getenv("GITHUB_REPOSITORY") ?: "AnanthKrishnaJ/miruro-cloudstream")
    }
    extensions.configure<LibraryExtension> {
        namespace = "dev.ananth.miruro"
        compileSdk = 35
        defaultConfig {
            minSdk = 21
        }
        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = JavaVersion.VERSION_1_8
        }
    }

    tasks.withType<KotlinJvmCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_1_8)
            freeCompilerArgs.addAll("-Xno-call-assertions", "-Xno-param-assertions", "-Xno-receiver-assertions")
        }
    }
    dependencies {
        "implementation"("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
        "implementation"("com.github.Blatzar:NiceHttp:0.4.18")
        "implementation"("com.fasterxml.jackson.core:jackson-databind:2.13.1")
        "implementation"("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        "testImplementation"("junit:junit:4.13.2")
    }
}
