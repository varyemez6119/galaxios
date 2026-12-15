plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.kiriko.app"
    compileSdk { version = release(37) }

    defaultConfig {
        applicationId = "com.kiriko.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            // Kişisel kullanım: debug anahtarıyla imzalı, telefona doğrudan kurulur
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    lint { checkReleaseBuilds = false; abortOnError = false }
    androidResources { noCompress += "onnx" }
    packaging {
        resources { excludes += setOf("META-INF/*.kotlin_module", "META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/DEPENDENCIES") }
    }
}

dependencies {
    implementation(project(":obd"))
    implementation(project(":hud"))
    implementation(project(":sensor"))
    implementation(project(":radar"))
    implementation(project(":sinyal"))
    implementation(project(":panel"))
    implementation("androidx.core:core-ktx:1.19.1")
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation("androidx.compose.material:material-icons-extended")
}
