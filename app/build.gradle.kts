plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

android {
    namespace = "com.hyperdm.app"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.hyperdm.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Orchestrator isolates each gate in its own process. Package data is NOT cleared:
        // the physical-phone policy preserves existing app state (no uninstall, pm clear or
        // clearPackageData), so instrumentation runs must never wipe com.hyperdm.app.
        testInstrumentationRunnerArguments["clearPackageData"] = "false"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        release {
            // R8: shrink/obfuscate code and drop resources no code references.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Uses env-var-backed signingConfig when HYPERDM_KEYSTORE_* are provided in CI/local env;
            // otherwise produces an unsigned APK/AAB so no signing material lives in the repo.
            signingConfig = signingConfigs.findByName("release")
        }
        // The debug build type is left at its defaults (no minification), so the debug
        // build is unchanged by these release settings.
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // Per-test process isolation; pairs with clearPackageData above.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        unitTests {
            // Robolectric needs the merged manifest and resources to run service tests on the JVM.
            isIncludeAndroidResources = true
        }
    }

    signingConfigs {
        val keystorePath = System.getenv("HYPERDM_KEYSTORE_PATH")
        val keystorePassword = System.getenv("HYPERDM_KEYSTORE_PASSWORD")
        val keyAlias = System.getenv("HYPERDM_KEY_ALIAS")
        val keyPassword = System.getenv("HYPERDM_KEY_PASSWORD")
        if (!keystorePath.isNullOrBlank() &&
            !keystorePassword.isNullOrBlank() &&
            !keyAlias.isNullOrBlank() &&
            !keyPassword.isNullOrBlank()
        ) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    packaging {
        jniLibs {
            // GeckoView ships 16 KB-aligned native libraries; keep them uncompressed.
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    sourceSets {
        getByName("main") {
            res.srcDirs("src/main/res")
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.ui.tooling.preview)

    implementation(libs.navigation.compose)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.room.runtime)
    implementation(libs.work.runtime.ktx)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource)
    implementation(libs.media3.common)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)

    implementation(libs.mlkit.translate)
    implementation(libs.androidx.biometric)
    implementation(libs.geckoview)

    implementation(project(":core"))
    implementation(project(":browser"))
    implementation(project(":media"))
    implementation(project(":downloads"))
    implementation(project(":storage"))

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)

    // Instrumentation tests (app/src/androidTest). The androidx.test artifacts are pinned in
    // the version catalog; the Compose test artifacts are versioned by the Compose BOM.
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    // Compose UI test pulls Espresso 3.5.0 transitively; 3.5.0's input injection reflects
    // InputManager.getInstance(), which API 37 no longer exposes. Pin a compatible release.
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation(project(":testing"))
    androidTestUtil(libs.androidx.test.orchestrator)
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
