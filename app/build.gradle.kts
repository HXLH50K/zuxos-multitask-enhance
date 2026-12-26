import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val signingPropsFile: File? = sequenceOf(
    System.getenv("SIGNING_CONFIG_PATH")?.takeIf { it.isNotBlank() }?.let { File(it) },
    File(System.getProperty("user.home"), "OneDrive/keys/zuxos-multitask-enhance/signing.properties")
).firstOrNull { it != null && it.isFile }

android {
    namespace = "com.hxlh50k.zuxosmultitaskenhance"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hxlh50k.zuxosmultitaskenhance"
        minSdk = 34
        targetSdk = 36
        versionCode = 3
        versionName = "1.0.2"
    }

    signingConfigs {
        if (signingPropsFile != null) {
            create("release") {
                val props = Properties().apply {
                    signingPropsFile.inputStream().use { load(it) }
                }
                val rawStoreFile = props.getProperty("storeFile")
                storeFile = File(rawStoreFile).let {
                    if (it.isAbsolute) it else File(signingPropsFile.parentFile, rawStoreFile)
                }
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/*.version"
            excludes += "kotlin/**"
            excludes += "kotlin-tooling-metadata.json"
        }
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
}
