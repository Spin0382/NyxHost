import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("androidx.baselineprofile")
}

// La firma propia se toma de keystore.properties (ignorado por git). Mientras no exista
// o no tenga contraseña/alias, debug y release usan la debug keystore: así los APKs de
// prueba comparten firma con el de desarrollo instalado y no hay que desinstalar nada.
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
        // targetSdk 28 es deliberado (exec de los runtimes Termux en el data dir,
        // exactamente como Termux) y no publicamos en Play: el único check fatal
        // que sobra es ese requisito de Play.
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
        // Metadatos de Kotlin (solo los usa kotlin-reflect, que no está) y de
        // coroutines-debug (no está): nada de esto hace falta en runtime.
        resources.excludes += "META-INF/*.kotlin_module"
        resources.excludes += "DebugProbesKt.bin"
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
    implementation("org.tukaani:xz:1.9")

    // Instala el baseline profile en el dispositivo tras cada actualización.
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    baselineProfile(project(":baselineprofile"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
