plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.smartdeck.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.smartdeck.app"
        minSdk = 33
        targetSdk = 36
        versionCode = 16
        versionName = "0.2.11"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Firmado con la clave de depuracion: es una app personal instalada por adb.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("top.yukonga.miuix.kmp:miuix:0.8.8")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    // Los desplegables de miuix lo necesitan y esta version de activity-compose no lo aporta.
    implementation("androidx.navigationevent:navigationevent-compose:1.0.2")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    // API interna de Android que usa el puente (ver hiddenapi/): solo para compilar.
    compileOnly(project(":hiddenapi"))
}
