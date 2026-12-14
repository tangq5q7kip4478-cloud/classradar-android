plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localPreview = providers.gradleProperty("classRadarPreview").map { it.toBoolean() }.getOrElse(false)
val uiStyle = providers.gradleProperty("classRadarStyle").orElse("granola").get().lowercase()
val isBraunStyle = uiStyle == "braun"

android {
    namespace = "com.classradar.app"
    compileSdk = 34

    sourceSets {
        getByName("main") {
            res.srcDir(if (isBraunStyle) "src/styleBraun/res" else "src/styleGranola/res")
        }
    }

    defaultConfig {
        applicationId = "com.classradar.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 11
        versionName = "1.6.0"
        manifestPlaceholders["launcherLabel"] = "@string/app_name"
        resValue("string", "ui_style", if (isBraunStyle) "braun" else "granola")
    }

    signingConfigs {
        val ksPath = System.getenv("SIGNING_KEYSTORE_FILE")
        if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
            create("stable") {
                storeFile = file(ksPath)
                storePassword = System.getenv("SIGNING_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (localPreview) {
                applicationIdSuffix = if (isBraunStyle) ".braun" else ".preview"
                versionNameSuffix = if (isBraunStyle) "-braun-preview" else "-convolution-preview"
                manifestPlaceholders["launcherLabel"] =
                    if (isBraunStyle) "ClassRadar 博朗仪器" else "ClassRadar 燕麦纸"
            } else {
                signingConfigs.findByName("stable")?.let {
                    signingConfig = it
                }
            }
        }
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

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
