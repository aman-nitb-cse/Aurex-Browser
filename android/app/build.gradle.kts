import com.android.build.api.variant.LibraryAndroidComponentsExtension
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("kotlin-android")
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
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aurex.browser"
        minSdk = 26
        targetSdk = 35
        versionCode = 13
        versionName = "13.0.0"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(storeFileProp!!)
                storePassword = storePassProp
                keyAlias = keyAliasProp
                keyPassword = keyPassProp
            }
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
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-auth:21.3.0")
}

flutter {
    source = "../.."
}

// Ensure all Android library plugins compile against at least SDK 36.
rootProject.subprojects {
    val sub = this
    if (sub.name != "app") {
        sub.plugins.withId("com.android.library") {
            sub.extensions
                .findByType(LibraryAndroidComponentsExtension::class.java)
                ?.finalizeDsl { ext ->
                    if ((ext.compileSdk ?: 0) < 36) {
                        ext.compileSdk = 36
                    }
                }
        }
    }
}
