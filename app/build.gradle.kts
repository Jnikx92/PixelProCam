import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

android {
    namespace = "com.nico.pixelprocam"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nico.gcampro"
        minSdk = 29
        targetSdk = 36
        versionCode = 137
        versionName = "6.22"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // Firma fissa solo per gli APK di prova: così ogni nuova prova si installa sopra la precedente
        create("prova") {
            storeFile = file("prova.keystore")
            storePassword = "android"
            keyAlias = "prova"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk {
                debugSymbolLevel = "FULL"
            }
        }
        debug {
            isDebuggable = true
        }
        // APK da provare sul telefono: ottimizzato come la versione Play e installabile accanto a quella ufficiale
        create("prova") {
            initWith(getByName("release"))
            applicationIdSuffix = ".prova"
            versionNameSuffix = "-prova"
            signingConfig = signingConfigs.getByName("prova")
            ndk {
                debugSymbolLevel = "NONE"
                // Solo telefoni a 64 bit: l'APK da scaricare pesa molto meno. Il collaudo usa -PabiProva=x86_64
                abiFilters += (findProperty("abiProva") as String? ?: "arm64-v8a").split(",")
            }
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
        textReport = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val cameraxVersion = "1.7.0"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("androidx.camera:camera-extensions:$cameraxVersion")
    implementation("androidx.camera:camera-video:$cameraxVersion")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    // Porta sul telefono l'elenco di baseline-prof.txt anche quando l'app non arriva dal Play Store
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
}
