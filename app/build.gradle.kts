plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "gg.neighbor.musedive"
    compileSdk = 36

    defaultConfig {
        // Side-by-side probe: separate package so it installs next to the
        // working MuseDive (different signing key) with no uninstall/re-pair.
        applicationId = "gg.neighbor.musedive.roomprobe"
        // 26: notification channels, startForegroundService and continued gestures (DESIGN.md "SDK levels").
        minSdk = 26
        targetSdk = 36
        versionCode = 101
        versionName = "0.1.1-room-probe"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            // BouncyCastle jars each ship the same license files.
            excludes += setOf(
                "META-INF/LICENSE.md",
                "META-INF/LICENSE",
                "META-INF/NOTICE.md",
                "META-INF/NOTICE",
            )
        }
    }

    testOptions {
        // Robolectric screenshot tests need the merged resources.
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":avatar"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.kadb)
    constraints {
        // Kadb pulls core-ktx 1.18, which requires compileSdk 37; pin to the
        // newest line that still compiles against android-36.
        implementation("androidx.core:core-ktx:1.17.0") {
            version { strictly("1.17.0") }
            because("core-ktx 1.18 requires compileSdk 37")
        }
        implementation("androidx.core:core:1.17.0") {
            version { strictly("1.17.0") }
            because("core 1.18 requires compileSdk 37")
        }
        // Kadb brings bcutil 1.83, whose classes duplicate bcprov 1.87.
        implementation("org.bouncycastle:bcutil-jdk18on:1.87") {
            version { strictly("1.87") }
            because("align BouncyCastle with bcprov 1.87")
        }
        implementation("org.bouncycastle:bcpkix-jdk18on:1.87") {
            version { strictly("1.87") }
            because("align BouncyCastle with bcprov 1.87")
        }
        implementation("org.bouncycastle:bcpg-jdk18on:1.87") {
            version { strictly("1.87") }
            because("align BouncyCastle with bcprov 1.87")
        }
    }
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

tasks.withType<Test>().configureEach {
    dependsOn(":avatar:buildHostPixel")
    inputs.files(rootProject.fileTree("avatar/build/host"))
    systemProperty("musedive.avatar.hostLibrary",
        rootProject.file("avatar/build/host/" + System.mapLibraryName("musepixel")).absolutePath)
}
