plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Backend address baked into the build. Override with -PkipimoApi=https://api.example.org
val kipimoApi: String = (project.findProperty("kipimoApi") as String?) ?: "https://api.kipimo.example"
// The clinic config public key (130 hex characters, from `node tools/kipimo_sign.js keygen`). Empty means every config bundle counts as unsigned.
val kipimoConfigPubkey: String = (project.findProperty("kipimoConfigPubkey") as String?) ?: ""

android {
    namespace = "app.kipimo"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.kipimo"
        minSdk = 26
        targetSdk = 36
        versionCode = (project.findProperty("kipimoVersionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("kipimoVersionName") as String?) ?: "1.0.0"
        buildConfigField("String", "API_BASE", "\"$kipimoApi\"")
        buildConfigField("String", "CONFIG_PUBKEY", "\"$kipimoConfigPubkey\"")
        resourceConfigurations += listOf("en", "sw")
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("KIPIMO_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("KIPIMO_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KIPIMO_KEY_ALIAS")
                keyPassword = System.getenv("KIPIMO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val rel = signingConfigs.getByName("release")
            if (rel.storeFile != null) signingConfig = rel
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    lint { abortOnError = false }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")

    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
