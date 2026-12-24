plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.saque.volei"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.saque.volei"
        minSdk = 29
        targetSdk = 35
        versionCode = (project.findProperty("codigoVersao") as String?)?.toIntOrNull() ?: 1
        versionName = "2.3.2"
    }

    // chave própria guardada no GitHub (cache), para todas as versões terem a mesma assinatura
    val chave = System.getenv("SAQUE_KEYSTORE")
    signingConfigs {
        create("saque") {
            if (chave != null) {
                storeFile = file(chave)
                storePassword = "saque-app"
                keyAlias = "saque"
                keyPassword = "saque-app"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // sem isto o Android roda o app em modo de depuração, bem mais lento
            isDebuggable = false
            if (chave != null) signingConfig = signingConfigs.getByName("saque")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    val media3 = "1.6.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-transformer:$media3")
    implementation("androidx.media3:media3-effect:$media3")
}
