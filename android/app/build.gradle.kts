import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("dev.flutter.flutter-gradle-plugin")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingVal(prop: String, env: String): String? =
    (keystoreProps.getProperty(prop) ?: System.getenv(env))?.takeIf { it.isNotBlank() }

val storeFileProp = signingVal("storeFile", "AUREX_KEYSTORE_FILE")
val storePassProp = signingVal("storePassword", "AUREX_STORE_PASSWORD")
val keyAliasProp = signingVal("keyAlias", "AUREX_KEY_ALIAS")
val keyPassProp = signingVal("keyPassword", "AUREX_KEY_PASSWORD")
val hasReleaseSigning = storeFileProp != null && storePassProp != null &&
    keyAliasProp != null && keyPassProp != null

android {
    namespace = "com.aurex.browser"
    compileSdk = maxOf(35, flutter.compileSdkVersion)

    defaultConfig {
        applicationId = "com.aurex.browser"
        minSdk = 29
        targetSdk = 35
        versionCode = 23
        versionName = "5.0.0"
        manifestPlaceholders["appName"] = "Aurex Browser"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // Strip ~70 unused library locales (Aurex translates all 36 languages via bundled glossary)
    androidResources {
        localeFilters += listOf("en")
    }

    signingConfigs {
        val sf = storeFileProp
        val sp = storePassProp
        val ka = keyAliasProp
        val kp = keyPassProp
        if (sf != null && sp != null && ka != null && kp != null) {
            create("aurex") {
                storeFile = rootProject.file(sf)
                storePassword = sp
                keyAlias = ka
                keyPassword = kp
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            manifestPlaceholders["appName"] = "Aurex Debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("aurex")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
            excludes += setOf("**/x86/**", "**/x86_64/**", "**/armeabi-v7a/**", "**/armeabi/**")
        }
        resources {
            excludes += listOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/**/LICENSE*",
                "META-INF/**/NOTICE*",
                "META-INF/*.kotlin_module",
                "kotlin/**/*.kotlin_builtins",
                "play-services-*.properties",
                "okhttp3/internal/publicsuffix/NOTICE",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "META-INF/com/android/build/gradle/app-metadata.properties",
                "META-INF/version-control-info.textproto",
                "META-INF/*.version",
                "META-INF/proguard/*"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.webkit:webkit:1.13.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}

flutter {
    source = "../.."
}
