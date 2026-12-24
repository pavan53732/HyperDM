plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.hyperdm.media"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core"))
    // Contract types for the filter engine adapter: both matcher interfaces live in
    // :browser (Assignment 6/7). Same direction as :storage depending on :browser for
    // its persistence contracts; acyclic because :browser does not depend on :media.
    implementation(project(":browser"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
