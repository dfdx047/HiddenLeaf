// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.dfdx047.hiddenleaf"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dfdx047.hiddenleaf"
        minSdk = 29
        targetSdk = 35
        // CI passes the tag (android-v0.1.0 -> 0.1.0) and the run number; a local build is named after the line below
        val vName = System.getenv("HL_VERSION_NAME") ?: "0.2.3"
        val vParts = vName.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        // 0.1.0-beta -> 10001, 0.1.0-beta.2 -> 10002, 0.1.0 -> 10099: a later beta and the final release install over
        // the earlier one (the app's updater compares the names the same way, data/AppUpdates.kt)
        val vSuffix = vName.substringAfter('-', "")
        val vPre = if (vSuffix.isEmpty()) 99 else (Regex("""(\d+)$""").find(vSuffix)?.value?.toIntOrNull() ?: 1).coerceIn(1, 98)
        versionCode = System.getenv("HL_VERSION_CODE")?.toInt()
            ?: maxOf(1, (vParts.getOrElse(0) { 0 } * 10000 + vParts.getOrElse(1) { 0 } * 100 + vParts.getOrElse(2) { 0 }) * 100 + vPre)
        versionName = vName

        // The recompiled engine is arm64 only.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Release signing: a keystore given by the environment (CI secrets), else the debug key.
    val ks = System.getenv("HL_KEYSTORE")
    signingConfigs {
        // Test builds (debug, and the nightly): one fixed key kept in the repository, so a newer build installs over
        // the old one and keeps the game's data. Not for publishing.
        getByName("debug") {
            storeFile = file("hiddenleaf-test.jks")
            storePassword = "hiddenleaf"
            keyAlias = "hiddenleaf-test"
            keyPassword = "hiddenleaf"
        }
        if (ks != null && file(ks).exists()) {
            create("release") {
                storeFile = file(ks)
                storePassword = System.getenv("HL_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("HL_KEY_ALIAS")
                keyPassword = System.getenv("HL_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // no R8: the release runs the same classes as the debug build the phones were tested with (the engine dominates the
            // size anyway, and JNI finds its Kotlin side by name)
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        // screenshots of the screens and of the on-screen controller (src/test, Robolectric with native graphics)
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.systemProperty("hl.shots", rootProject.file("build/shots").path) }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/changelogs"))
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // the engine is installed as files, with its symbols (crash reports name the functions)
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/libun5.so"
        }
    }
}

val syncChangelogsToAssets by tasks.registering(Copy::class) {
    from(rootProject.file("..")) {
        include("CHANGELOG.md", "CHANGELOG.pt-BR.md", "CHANGELOG.es.md")
    }
    into(layout.buildDirectory.dir("generated/changelogs/changelog"))
}

tasks.named("preBuild") {
    dependsOn(syncChangelogsToAssets)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
