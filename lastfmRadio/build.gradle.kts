import com.android.build.gradle.internal.tasks.CompileArtProfileTask

// LFM-RADIO fork: Last.fm Radio module (SPEC.md §3.1). Pure Kotlin; targets mirror lastfm/build.gradle.kts.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.android.lint)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    android {
        namespace = "org.simpmusic.lastfmradio"
        compileSdk {
            version = release(37) { minorApiLevel = 2 }
        }
        minSdk = 26
    }

    // Declared only because core/data has iOS targets and will depend on this module. Never built
    // or tested here (SPEC §3.1); Apple targets can't compile on the Windows dev host anyway.
    iosArm64()
    iosSimulatorArm64()

    jvm()

    sourceSets {
        commonMain {
            dependencies {
                implementation(libs.kotlin.stdlib)
                implementation(projects.common)
                implementation(projects.ktorExt)
                // `api`: HttpClient and okio's Path/FileSystem appear in this module's public signatures.
                api(libs.ktor.client.core)
                api(libs.okio)
                implementation(libs.kotlinx.serialization.json)
            }
        }
        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
                // Not in upstream's version catalog. Pinned to the catalog's versions so they move with
                // upstream upgrades without editing upstream's libs.versions.toml.
                implementation("io.ktor:ktor-client-mock:${libs.versions.ktor.get()}")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.coroutines.android.get()}")
                implementation("com.squareup.okio:okio-fakefilesystem:${libs.versions.okio.get()}")
            }
        }
    }
}

tasks.withType<CompileArtProfileTask> {
    enabled = false
}

// Station preview (SPEC §6.2): ./gradlew :lastfmRadio:previewStation --args="--user <name> --station discovery --n 50"
// Runs the jvm target's main() with its runtime classpath. The tool reads the API key from
// local.properties itself, so the key never passes through Gradle's configuration (or its cache).
tasks.register<JavaExec>("previewStation") {
    group = "lastfm radio"
    description = "Prints a station's picks and balance report from live Last.fm data."
    val main = kotlin.jvm().compilations.getByName("main")
    classpath(main.output.allOutputs, main.runtimeDependencyFiles)
    mainClass.set("org.simpmusic.lastfmradio.preview.PreviewStationKt")
    // Windows consoles default to a legacy code page, which garbles non-Latin artist names.
    jvmArgs("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    systemProperty("lfm.localProperties", rootProject.file("local.properties").absolutePath)
    // Under build/: gitignored, and the cached responses are personal listening data.
    systemProperty("lfm.cacheDir", layout.buildDirectory.dir("preview-cache").get().asFile.absolutePath)
}
