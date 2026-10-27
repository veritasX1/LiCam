import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    // android.util.Log in Unit-Tests (PortraetEntzerrungTest) liefert dann nur Vorgabewerte
    testOptions { unitTests.isReturnDefaultValues = true }
    namespace = "io.github.veritasx1.licam"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.veritasx1.licam"
        // LiUI/LiMaterial (Glas, Fensterunschärfe) brauchen Android 12
        minSdk = 31
        targetSdk = 35
        versionCode = 106
        versionName = "0.8.86"
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
            // R8 für die Abnahme der Bildzeiten (Debug-Compose ist deutlich langsamer)
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Einheitliche Bedienelemente und Materialien aller Li-Apps als gemeinsamer Quellordner (~/LiUI/README.md)
    sourceSets["main"].java.srcDirs(
        "../../LiUI/compose/src",
        "../../LiMaterial/kern/src",
        "../../LiMaterial/compose/src",
    )

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Optionale KI-Tiefe (ncnn, ki.cpp); nur 64-Bit-ARM und x86_64 (Emulator)
    ndkVersion = "28.2.13676358"
    defaultConfig {
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    packaging {
        resources.excludes.add("/META-INF/{AL2.0,LGPL2.1}")
    }
}

// Kotlin wie Java auf 17, sonst nimmt Kotlin die Version des Gradle-JDK (M1: 21) und der Build bricht ab
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    val cameraxVersion = "1.6.2"   // wie Schmalfilm/VolksKamera, liegt im Gradle-Cache
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("androidx.camera:camera-video:$cameraxVersion")
    // QR-Codes: klassische Bildverarbeitung, offline, Apache-2.0 (Recherche K6)
    implementation("com.google.zxing:core:3.5.3")
    // EXIF beim Anwenden eines Stils erhalten (K11)
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
}
