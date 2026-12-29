plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.supersonic.remote"
    compileSdk = 34
    buildToolsVersion = "34.0.0"

    val appVersionName = System.getenv("APP_VERSION_NAME")
        ?.trim()
        ?.removePrefix("v")
        ?.removePrefix("V")
        ?.takeIf { it.isNotEmpty() }
        ?: "0.2.0"

    val computedVersionCode = Regex("""^(\d+)\.(\d+)\.(\d+)""")
        .find(appVersionName)
        ?.let { m ->
            val maj = m.groupValues[1].toIntOrNull() ?: 0
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val pat = m.groupValues[3].toIntOrNull() ?: 0
            maj * 10000 + min * 100 + pat
        }
        ?: 1

    val appVersionCode = System.getenv("APP_VERSION_CODE")
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it > 0 }
        ?: computedVersionCode.coerceAtLeast(1)

    defaultConfig {
        applicationId = "com.supersonic.remote"
        minSdk = 19
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
        multiDexEnabled = true
    }

    signingConfigs {
        create("release") {
            val storePath = System.getenv("RELEASE_KEYSTORE_PATH")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "../keystore/supersonic-release.jks"
            storeFile = file(storePath)
            storePassword = System.getenv("RELEASE_STORE_PASSWORD")?.takeIf { it.isNotEmpty() } ?: "supersonic"
            keyAlias = System.getenv("RELEASE_KEY_ALIAS")?.takeIf { it.isNotEmpty() } ?: "supersonic"
            keyPassword = System.getenv("RELEASE_KEY_PASSWORD")?.takeIf { it.isNotEmpty() } ?: "supersonic"
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }

    buildFeatures {
        viewBinding = true
    }

    lint {
        abortOnError = true
        error += setOf("NewApi", "InlinedApi")
        checkDependencies = false
    }

    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    implementation(project(":ma-client"))
    implementation(project(":ha-client"))

    implementation("androidx.multidex:multidex:2.0.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.viewpager2:viewpager2:1.0.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.2")
    implementation("com.google.android.material:material:1.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    testImplementation("junit:junit:4.13.2")
}
