// TracerPlay: CarPlay (DiPlay) on the Yamaha dash over our own SDL session.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing, from the environment (CI secrets or a local keystore); unsigned without it.
val releaseKeystore = providers.environmentVariable("TRACERPLAY_KEYSTORE").orNull?.let { file(it) }?.takeIf { it.exists() }

// CarPlay's accessory identity, local only: DIPLAY_AUTH_ASSETS_DIR=~/.carlink-private. Only
// offline-mfi/ goes into the APK, never the signing material next to it.
val authAssets = providers.environmentVariable("DIPLAY_AUTH_ASSETS_DIR").orNull?.let { file(it).canonicalFile }

android {
    namespace = "com.tracerplay"
    compileSdk { version = release(37) }

    defaultConfig {
        // A new id while it is being built, so the working app stays installed beside it.
        applicationId = "com.tracerplay.next"
        minSdk = 29
        targetSdk = 37
        // CI passes the tag (v2.1.0 -> 2.1.0, versionCode 20100); local builds stay 2.0.0.
        val version = providers.environmentVariable("TRACERPLAY_VERSION").orNull ?: "2.0.0"
        versionName = version
        versionCode = version.split('.').map { it.toIntOrNull() ?: 0 }.let { (it + listOf(0, 0, 0)).take(3) }
            .let { (major, minor, patch) -> major * 10_000 + minor * 100 + patch }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    authAssets?.let { dir ->
        val onlyMfi = layout.buildDirectory.dir("generated/authAssets").get().asFile
        copy { from(dir.resolve("offline-mfi")); into(onlyMfi.resolve("offline-mfi")) }
        sourceSets.getByName("main").assets.directories.add(onlyMfi.path)
    }

    signingConfigs {
        releaseKeystore?.let { store ->
            create("release") {
                storeFile = store
                storePassword = providers.environmentVariable("TRACERPLAY_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("TRACERPLAY_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("TRACERPLAY_KEY_PASSWORD").get()
            }
        }
    }

    buildFeatures { compose = true }

    buildTypes {
        debug { ndk { abiFilters += "x86_64" } } // the emulator
        release {
            // Shrinks only unused library code (the icon set); nothing is renamed or rewritten.
            isMinifyEnabled = true
            proguardFiles("proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources { localeFilters += listOf("en") }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/NOTICE",
                "META-INF/NOTICE.txt", "META-INF/*.kotlin_module", "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "DebugProbesKt.bin",
            )
        }
    }
    lint {
        disable += "PackagedPrivateKey"
        // Lint the library modules too, against this app's minSdk.
        checkDependencies = true
        // Problems that predate the lint check in CI. New errors fail the build, new warnings do not.
        baseline = file("lint-baseline.xml")
    }
}

dependencies {
    implementation(project(":sdl"))
    implementation(project(":carplay-common"))
    implementation(project(":carplay-shared"))
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    testImplementation(libs.junit)
}
