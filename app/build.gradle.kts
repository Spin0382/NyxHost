import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("androidx.baselineprofile")
}

// The app's own signature comes from keystore.properties (git-ignored). While it is absent
// or lacks a password/alias, debug and release use the debug keystore, so test APKs share
// the signature of the installed dev build and nothing has to be uninstalled.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.isFile) keystorePropertiesFile.inputStream().use { load(it) }
}
val customKeyReady = keystorePropertiesFile.isFile &&
    !keystoreProperties.getProperty("storePassword").isNullOrBlank() &&
    !keystoreProperties.getProperty("keyAlias").isNullOrBlank()

android {
    namespace = "com.serverbox"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.serverbox"
        // Fijado para que AGP no escoja el suyo y CI instale exactamente este.
        ndkVersion = "26.1.10909125"
        minSdk = 26
        // Android 10+ blocks exec() of files in the app's writable data dir for apps
        // targeting API 29+. Running the bundled Termux runtimes (java/mono/pumpkin)
        // needs the legacy behavior, exactly like Termux (which pins targetSdk 28).
        targetSdk = 28
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Only Spanish (app default) and English library strings are shipped.
        resourceConfigurations += listOf("es", "en")
    }

    signingConfigs {
        if (customKeyReady) {
            create("pocket") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                    ?: keystoreProperties.getProperty("storePassword")
            }
        }
    }

    buildTypes {
        debug {
            if (customKeyReady) signingConfig = signingConfigs.getByName("pocket")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (customKeyReady) {
                signingConfigs.getByName("pocket")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "proguard-release.pro"
            )
        }
    }

    buildFeatures {
        compose = true
    }

    // Bloque de dependencias de Play (no publicamos en Play): fuera del APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        // targetSdk 28 is deliberate (Termux runtimes exec from the data dir, exactly like
        // Termux) and the app is not on Play: that Play requirement is the only fatal check
        // not worth having.
        disable += "ExpiredTargetSdkVersion"
    }



    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Kotlin metadata (only read by kotlin-reflect, not a dependency) and
        // coroutines-debug (not a dependency): none of it is needed at runtime.
        resources.excludes += "META-INF/*.kotlin_module"
        resources.excludes += "DebugProbesKt.bin"
    }
}

// --- core Rust (libserverbox_core) ------------------------------------------

// The crate lives outside the module and is built with cargo. JVM tests need the host
// .so on java.library.path; the APK needs one per ABI in jniLibs (requires the NDK and
// the rustup targets).
val coreDir = rootDir.resolve("native/serverbox-core")
val coreTestLib = layout.buildDirectory.dir("core-test-lib")

tasks.register("buildCoreHostLib") {
    inputs.dir(coreDir.resolve("src"))
    inputs.file(coreDir.resolve("Cargo.toml"))
    outputs.file(coreTestLib.map { it.file("libserverbox_core.so") })
    doLast {
        exec { workingDir = coreDir; commandLine("cargo", "build", "--release") }
        copy {
            from(coreDir.resolve("target/release/libserverbox_core.so"))
            into(coreTestLib)
        }
    }
}

tasks.withType<Test>().configureEach {
    dependsOn("buildCoreHostLib")
    systemProperty("java.library.path", coreTestLib.get().asFile.absolutePath)
}

// Per-ABI binaries for the APK. Without the NDK the task fails when invoked; assemble does
// not depend on it yet (run it by hand, or wire it once the NDK is pinned).
tasks.register("cargoBuildCore") {
    doLast {
        val toolchain = android.ndkDirectory
            .resolve("toolchains/llvm/prebuilt/linux-x86_64/bin")
        // (abi, target de Rust, clang del NDK con el sufijo de la API, minSdk 26)
        listOf(
            "arm64-v8a" to ("aarch64-linux-android" to "aarch64-linux-android26-clang"),
            "armeabi-v7a" to ("armv7-linux-androideabi" to "armv7a-linux-androideabi26-clang"),
            "x86_64" to ("x86_64-linux-android" to "x86_64-linux-android26-clang"),
        ).forEach { (abi, pair) ->
            val (rustTarget, clang) = pair
            exec {
                workingDir = coreDir
                commandLine("cargo", "build", "--release", "--target", rustTarget)
                // ring (TLS) compila C propio: necesita el clang del NDK, no solo el linker.
                val cc = toolchain.resolve(clang).absolutePath
                environment("CC_$rustTarget", cc)
                environment("AR_$rustTarget", toolchain.resolve("llvm-ar").absolutePath)
                environment(
                    "CARGO_TARGET_${rustTarget.uppercase().replace('-', '_')}_LINKER",
                    toolchain.resolve(clang),
                )
                environment("RUSTFLAGS", "-C link-arg=-Wl,-z,max-page-size=16384")
            }
            copy {
                from(coreDir.resolve("target/$rustTarget/release/libserverbox_core.so"))
                into(file("src/main/jniLibs/$abi"))
            }
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.05.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    // 2.8.7 incluye la regla consumer que arregla el crash de LocalLifecycleOwner
    // con R8 full mode (issuetracker.google.com/issues/346808608).
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    // Only the tests build synthetic .deb files; extraction lives in Rust.
    testImplementation("org.tukaani:xz:1.9")

    // Installs the baseline profile on the device after every update.
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    baselineProfile(project(":baselineprofile"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
