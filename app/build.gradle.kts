plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.schemaline"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "app.schemaline"
        minSdk = 26
        // 37 would need a permission for the local network, where most of these servers are.
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // The debug key is fine for installing on your own phones; a store needs its own key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "1200m"
            // The live tests run only when these name a SQL Server that may be written to; see the README.
            for (name in listOf("SCHEMALINE_SERVER", "SCHEMALINE_USER", "SCHEMALINE_PASSWORD", "SCHEMALINE_TRUST")) it.inputs.property(name, providers.environmentVariable(name).orElse(""))
            providers.environmentVariable("SCHEMALINE_TRUST").orNull?.let { store ->
                it.systemProperty("javax.net.ssl.trustStore", store)
                it.systemProperty("javax.net.ssl.trustStorePassword", "changeit")
            }
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
