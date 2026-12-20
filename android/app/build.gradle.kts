import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

// ---------------------------------------------------------------------------
// Rust core: cargo-ndk builds libferride_ffi.so for each ABI, then
// uniffi-bindgen generates the Kotlin bindings from the host library.
// Both outputs are registered as generated sources through the Variant API,
// so every assemble/test task depends on them automatically.
// ---------------------------------------------------------------------------

val repoRoot: Directory = rootProject.layout.projectDirectory.dir("..")
/** `assemble…Release` in this build: produce per-ABI release APKs. */
val abiSplits = gradle.startParameter.taskNames.any { it.contains("assemble") && it.contains("Release") }
val rustAbis = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
val rustSources = files(
    repoRoot.dir("crates"),
    repoRoot.file("Cargo.toml"),
    repoRoot.file("Cargo.lock"),
    repoRoot.file("rust-toolchain.toml"),
)

abstract class CargoNdkBuild : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input abstract val abis: ListProperty<String>

    @get:Input abstract val minApi: Property<Int>

    @get:Internal abstract val workspace: DirectoryProperty

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val args = mutableListOf("cargo", "ndk")
        abis.get().forEach { args += listOf("-t", it) }
        args += listOf("-P", minApi.get().toString(), "-o", out.absolutePath, "build", "--locked", "--release", "-p", "ferride-ffi")
        exec.exec {
            workingDir = workspace.get().asFile
            commandLine(args)
        }
    }
}

abstract class UniffiBindgen : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libraries: ConfigurableFileCollection

    @get:Input abstract val libraryRelPath: Property<String>

    @get:Internal abstract val workspace: DirectoryProperty

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val library = libraries.singleFile.resolve(libraryRelPath.get())
        exec.exec {
            workingDir = workspace.get().asFile
            commandLine(
                "cargo", "run", "--locked", "-p", "ferride-ffi", "--features", "bindgen", "--bin", "uniffi-bindgen", "--",
                "generate", "--library", library.absolutePath, "--language", "kotlin", "--no-format",
                "--out-dir", out.absolutePath,
            )
        }
    }
}

/**
 * Builds `libferride_ffi.so` for the build machine, so JVM unit tests
 * (Robolectric) can load the real Rust core through JNA: screenshots then show
 * actual tree-sitter highlighting instead of the fake model's regexes. Same
 * features as `uniffiBindgen`'s host build, so it mostly reuses that work.
 */
abstract class CargoHostBuild : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal abstract val workspace: DirectoryProperty

    @get:OutputFile abstract val library: RegularFileProperty

    @TaskAction
    fun build() {
        exec.exec {
            workingDir = workspace.get().asFile
            commandLine("cargo", "build", "--locked", "-p", "ferride-ffi", "--features", "bindgen", "--lib")
        }
    }
}

val hostLibName = when {
    System.getProperty("os.name").startsWith("Mac") -> "libferride_ffi.dylib"
    System.getProperty("os.name").startsWith("Windows") -> "ferride_ffi.dll"
    else -> "libferride_ffi.so"
}

val cargoHostBuild = tasks.register<CargoHostBuild>("cargoHostBuild") {
    group = "rust"
    description = "Builds the Rust core for this machine (JVM unit tests load it through JNA)"
    sources.from(rustSources)
    workspace.set(repoRoot)
    library.set(repoRoot.file("target/debug/$hostLibName"))
}

val cargoNdkBuild = tasks.register<CargoNdkBuild>("cargoNdkBuild") {
    group = "rust"
    description = "Builds libferride_ffi.so for ${rustAbis.keys} with cargo-ndk"
    sources.from(rustSources)
    abis.set(rustAbis.keys.toList())
    minApi.set(30)
    workspace.set(repoRoot)
    outputDir.set(layout.buildDirectory.dir("rust/jniLibs"))
}

val uniffiBindgen = tasks.register<UniffiBindgen>("uniffiBindgen") {
    group = "rust"
    description = "Generates Kotlin bindings for the Rust core with uniffi-bindgen"
    // From the host build: the release .so is stripped of .symtab, where UniFFI's
    // metadata lives; the metadata doesn't depend on the target.
    libraries.from(cargoHostBuild.flatMap { it.library })
    libraryRelPath.set("")
    workspace.set(repoRoot)
    outputDir.set(layout.buildDirectory.dir("generated/uniffi/kotlin"))
}

android {
    namespace = "dev.ferride"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.ferride"
        minSdk = 30
        targetSdk = 36
        versionCode = 3
        versionName = "1.2.0"
        // The launcher label; builds not signed with the release key replace it (see buildTypes).
        manifestPlaceholders["appLabel"] = "@string/app_name"
        // Release APKs for GitHub are split per ABI (below); AGP refuses abiFilters
        // together with ABI splits, and the splits' include list does the same job.
        if (!abiSplits) {
            ndk {
                abiFilters += rustAbis.keys
            }
        }
    }

    // One APK per ABI for GitHub releases (`assemble*Release`). Play gets per-ABI
    // APKs from the App Bundle, which keeps abiFilters (JNA ships more ABIs than
    // the Rust core; those must not be packaged).
    splits {
        abi {
            isEnable = abiSplits
            reset()
            include(*rustAbis.keys.toTypedArray())
            isUniversalApk = false
        }
    }

    // Storage differs by store (docs/ARCHITECTURE.md, "Storage"):
    // - play: app-private projects + folders from the system picker (SAF) + Ferrux.
    // - foss (F-Droid, GitHub): additionally all-files access, so device folders get real paths.
    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "ALL_FILES_ACCESS", "false")
        }
        create("foss") {
            dimension = "distribution"
            versionNameSuffix = "-foss"
            buildConfigField("boolean", "ALL_FILES_ACCESS", "true")
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
            if (keystorePath != null) {
                storeFile = file(keystorePath)
            }
            storePassword = System.getenv("STORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "upload"
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }

    // A build that is not signed with the release key is a different app, "Ferride (debug)" (dev.ferride.debug):
    // it installs beside a release install and never takes its place or blocks its next update.
    // CONTRIBUTING.md, "Debug builds".
    val debugApplicationIdSuffix = ".debug"
    val debugVersionNameSuffix = "-debug"
    val debugAppLabel = "Ferride (debug)"

    buildTypes {
        debug {
            applicationIdSuffix = debugApplicationIdSuffix
            versionNameSuffix = debugVersionNameSuffix
            manifestPlaceholders["appLabel"] = debugAppLabel
        }
        release {
            // R8: shrinks Compose and material-icons-extended (most of the dex) and unused resources.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val releaseKeystorePath = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
            if (releaseKeystorePath != null && file(releaseKeystorePath).isFile) {
                signingConfig = signingConfigs.getByName("release")
            } else if (providers.gradleProperty("ferride.signReleaseWithDebugKey").isPresent) {
                // CI installs the release build on the emulator to smoke-test R8's output:
                // `-Pferride.signReleaseWithDebugKey` signs it with the debug key (never for publishing),
                // under the debug applicationId.
                signingConfig = signingConfigs.getByName("debug")
                applicationIdSuffix = debugApplicationIdSuffix
                versionNameSuffix = debugVersionNameSuffix
                manifestPlaceholders["appLabel"] = debugAppLabel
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
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        jniLibs {
            excludes += "**/libferruxterm.so"
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                // Avoid repo1 rate limits on the shared runners when fetching the instrumented SDK.
                if (System.getenv("GITHUB_ACTIONS") == "true") it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
                it.maxHeapSize = "2g"
                // The host build of the Rust core (see cargoHostBuild).
                it.dependsOn(cargoHostBuild)
                it.inputs.file(cargoHostBuild.flatMap { t -> t.library })
                it.systemProperty("jna.library.path", repoRoot.dir("target/debug").asFile.absolutePath)
                // UniFFI's Android bindings free objects through android.system.SystemCleaner,
                // which Robolectric backs with the JDK's internal cleaner.
                // Sample file per language (shared with ferride-syntax's golden tests) for screenshots.
                val samples = repoRoot.dir("crates/ferride-syntax/samples")
                it.inputs.dir(samples).withPropertyName("syntaxSamples").withPathSensitivity(PathSensitivity.RELATIVE)
                it.systemProperty("ferride.samples.dir", samples.asFile.absolutePath)
                // MIT VS Code themes used as theme-fidelity fixtures (ferride-theme's tests).
                val themes = repoRoot.dir("crates/ferride-theme/tests/fixtures/themes")
                it.inputs.dir(themes).withPropertyName("themeFixtures").withPathSensitivity(PathSensitivity.RELATIVE)
                it.systemProperty("ferride.themes.dir", themes.asFile.absolutePath)
                it.jvmArgs("--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED", "--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED")
                // `-Pferride.snippetResources` runs only the snippet resource checks, each class (one case)
                // in a JVM of its own with a fixed, pre-touched heap; a normal run leaves them out.
                val resources = "dev/ferride/editor/resources/**"
                if (providers.gradleProperty("ferride.snippetResources").isPresent) {
                    it.include(resources)
                    it.setForkEvery(1)
                    it.maxParallelForks = 1
                    it.maxHeapSize = "1g"
                    it.jvmArgs("-Xms1g", "-XX:+AlwaysPreTouch")
                    it.testLogging.showStandardStreams = true
                    // Measurements are taken, never restored from an earlier run.
                    it.outputs.upToDateWhen { false }
                    it.outputs.cacheIf { false }
                } else {
                    it.exclude(resources)
                }
            }
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoNdkBuild, CargoNdkBuild::outputDir)
        variant.sources.kotlin?.addGeneratedSourceDirectory(uniffiBindgen, UniffiBindgen::outputDir)
    }
}

dependencies {
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.ferrux.client)
    implementation(libs.ferrux.terminal.view)
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(composeBom)
    testImplementation(libs.junit)
    // The JVM flavour of JNA (with the host's libjnidispatch) for loading the Rust core in unit tests.
    testImplementation(libs.jna)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
