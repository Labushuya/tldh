import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersionName = (findProperty("VERSION_NAME") as String?)
    ?: System.getenv("VERSION_NAME")
    ?: "0.7.6"
val appVersionCode = ((findProperty("VERSION_CODE") as String?)
    ?: System.getenv("VERSION_CODE")
    ?: "706").toInt()

/** NDK used to cross-compile whisper.cpp, TinyASR and transcribe.cpp; CI installs exactly this version via sdkmanager. */
val nativeNdkVersion = "27.2.12479018"

/**
 * Cross-compiles a recognizer's command line program for arm64-v8a with a script and stages it as
 * lib/arm64-v8a/lib*.so. The scripts pin the source commit and skip the build when their outputs are
 * already current.
 */
abstract class BuildNativeCli : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations

    @get:Inject
    abstract val fileSystemOperations: FileSystemOperations

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    /** Files of this repository the script builds from, besides itself. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val ndkDir: Property<String>

    @get:Internal
    abstract val workDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        // The script keeps its result in the work folder. Gradle empties the output folder of a task it
        // has not run yet, and with it what a CI cache has restored there.
        val built = workDir.dir("jniLibs").get()
        execOperations.exec {
            commandLine(
                "bash",
                script.get().asFile.absolutePath,
                ndkDir.get(),
                built.asFile.absolutePath,
                workDir.get().asFile.absolutePath
            )
        }
        fileSystemOperations.sync {
            from(built)
            into(outputDir)
        }
    }
}

fun registerNativeBuild(task: String, scriptName: String, dir: String, sourceDir: String? = null) = tasks.register<BuildNativeCli>(task) {
    script.set(rootProject.layout.projectDirectory.file("scripts/$scriptName"))
    sourceDir?.let { sources.from(rootProject.layout.projectDirectory.dir(it)) }
    ndkDir.set(androidComponents.sdkComponents.sdkDirectory.map { it.dir("ndk/$nativeNdkVersion").asFile.absolutePath })
    workDir.set(layout.buildDirectory.dir("$dir/work"))
    outputDir.set(layout.buildDirectory.dir("$dir/jniLibs"))
}

val buildWhisperCli = registerNativeBuild("buildWhisperCli", "build-whisper-android.sh", "whisper-native")
val buildTinyasrCli = registerNativeBuild("buildTinyasrCli", "build-tinyasr-android.sh", "tinyasr-native", "native/tinyasr-cli")
val buildCohereCli = registerNativeBuild("buildCohereCli", "build-cohere-android.sh", "cohere-native", "native/cohere-cli")
val releaseKeystoreFile = System.getenv("ANDROID_KEYSTORE_FILE")

val githubRepositoryRaw = (findProperty("GITHUB_REPOSITORY") as String?)
    ?: System.getenv("GITHUB_REPOSITORY")
    ?: ""
val githubRepository = githubRepositoryRaw.replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "dev.bitsbots.tldh"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.bitsbots.tldh"
        // Also read by scripts/create-release-manifest.sh, so the updater knows who can install a release.
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "GITHUB_REPOSITORY", "\"$githubRepository\"")
        buildConfigField("boolean", "UPDATER_ENABLED", "true")
        resValue("string", "distribution_channel", "stable")

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    if (!releaseKeystoreFile.isNullOrBlank()) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseKeystoreFile)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (!releaseKeystoreFile.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    testOptions {
        unitTests {
            // Engine and screen tests run the real app on Robolectric.
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "1500m"
                // Lists every test, so the CI log shows what ran and what was skipped.
                it.testLogging { events("passed", "skipped", "failed") }
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // The recognizers are executables, not loadable libraries: they must be extracted to disk on
            // install; their builds strip them, so AGP's own strip step must leave them alone.
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/libwhisper_cli*.so", "**/libtinyasr_cli.so", "**/libcohere_cli*.so")
        }
    }

    // The license texts belong in the APK; the settings show them.
    sourceSets.getByName("main").assets.directories.add("../licenses")
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildWhisperCli, BuildNativeCli::outputDir)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildTinyasrCli, BuildNativeCli::outputDir)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildCohereCli, BuildNativeCli::outputDir)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.04.01"))
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    // Real org.json for JVM unit tests; android.jar only ships stubs.
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation(platform("androidx.compose:compose-bom:2026.04.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")

    androidTestImplementation(platform("androidx.compose:compose-bom:2026.04.01"))
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
