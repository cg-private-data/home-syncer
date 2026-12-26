plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("kotlin-kapt")
}

android {
    namespace = "com.homesyncer.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.homesyncer.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            // tor-android ships native Tor binaries for four ABIs; phones use ARM.
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }

        val configuredUrl = (project.findProperty("homesyncer.serverUrl") as String?)
            ?: "http://192.168.10.26:8000"
        val configuredRemoteUrl = (project.findProperty("homesyncer.remoteUrl") as String?)
            ?: "http://3m6ekqkb276eyj2k72ojxbuakoxc746dwp6jdekynfeh7mnccguhvtad.onion:8000"
        val escapedUrl = configuredUrl.replace("\\", "\\\\").replace("\"", "\\\"")
        val escapedRemoteUrl = configuredRemoteUrl.replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$escapedUrl\"")
        buildConfigField("String", "DEFAULT_REMOTE_URL", "\"$escapedRemoteUrl\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")
    implementation("androidx.activity:activity-compose:1.9.0")

    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")

    implementation("androidx.work:work-runtime-ktx:2.9.1")

    implementation("info.guardianproject:tor-android:0.4.9.5") {
        // Keep this app's Kotlin 1.9 runtime instead of the library's newer declaration.
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
