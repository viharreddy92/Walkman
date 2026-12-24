import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Offline cache holds Kotlin 2.3.20 binaries; align what we cannot fetch.
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") {
            if (requested.name == "kotlin-stdlib" && requested.version != "2.3.20") {
                useVersion("2.3.20")
                because("offline cache holds 2.3.20")
            }
            if (requested.name in setOf(
                    "kotlin-build-tools-impl",
                    "kotlin-compiler-embeddable",
                    "kotlin-daemon-embeddable"
                ) && requested.version == "2.2.10"
            ) {
                useVersion("2.3.20")
                because("offline cache holds 2.3.20")
            }
        }
    }
}

// Release signing lives in local.properties (gitignored): signingStoreFile,
// signingStorePassword, signingKeyAlias, signingKeyPassword. The keystore
// itself stays outside the repo; without these the release build is unsigned.
val signingProps: Properties = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val appVersionName = "0.1"
val signingStoreFile: String? = signingProps.getProperty("signingStoreFile")
val signingStorePassword: String? = signingProps.getProperty("signingStorePassword")
val signingKeyAlias: String? = signingProps.getProperty("signingKeyAlias")
val signingKeyPassword: String? = signingProps.getProperty("signingKeyPassword")

android {
    namespace = "com.example.walkman"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.walkman"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (!signingStoreFile.isNullOrBlank()) {
            create("release") {
                storeFile = file(signingStoreFile)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        release {
            if (!signingStoreFile.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

// Name packages Walkman-<versionName>-<buildType>.apk, e.g. Walkman-0.1-release.apk,
// instead of AGP's default app-<buildType>.apk.
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set("Walkman-$appVersionName-${variant.name}.apk")
        }
    }
}

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    // Offline cache holds fragment up to 1.6.1; media3 pulls 1.5.4.
    implementation("androidx.fragment:fragment:1.6.1")
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.material)
    // Playback + network stack.
    implementation(libs.media3.exoplayer)
    // The HLS fallback in PlaybackService hands ExoPlayer APPLICATION_M3U8
    // items; without this module DefaultMediaSourceFactory throws
    // ClassNotFoundException for HlsMediaSource$Factory and kills the process.
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)
    implementation(libs.okhttp)
    implementation(libs.gson)
    // UI stack (layouts use these).
    implementation(libs.androidx.recyclerview)
    implementation(libs.shimmer)
    implementation(libs.ssp.android)
    implementation(libs.sdp.android)
    implementation(libs.swiperefreshlayout)
    implementation(libs.palette)
    implementation(libs.overscroll.decor.android)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
