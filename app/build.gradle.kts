plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI passes these. The SAME keystore every build => new APKs install over the old app (no uninstall needed).
val ksPath: String? = System.getenv("KEYSTORE_PATH")
val ksPass: String? = System.getenv("KEY_PASSWORD")

android {
    namespace = "com.vscoderoid.pro"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vscoderoid.pro"
        minSdk = 30
        targetSdk = 34
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()   // must only ever go up
        versionName = System.getenv("VERSION_NAME") ?: "1.0.0-local"
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (ksPath != null && ksPass != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = "vscoderoid"
                keyPassword = ksPass
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false; abortOnError = false }   // lint must not block beta builds
    // proot/loader/talloc must be extracted to nativeLibraryDir so they can be exec'd (Android W^X rule).
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.work:work-runtime:2.9.1")   // once-a-day, battery-friendly update discovery
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
}

// Fail the build loudly instead of shipping an APK that cannot start Debian.
val verifyProot by tasks.registering {
    doLast {
        listOf("libproot.so", "libproot-loader.so").forEach {
            if (!file("src/main/jniLibs/arm64-v8a/$it").exists())
                throw GradleException("Missing $it - run: bash tools/fetch-proot.sh")
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(verifyProot) }

// A release APK without the stable key would break updates later, so refuse to build one.
tasks.matching { it.name == "assembleRelease" }.configureEach {
    doFirst {
        if (ksPath == null || ksPass == null) throw GradleException("KEYSTORE_PATH / KEY_PASSWORD not set: refusing to build an unsigned/unstable release")
    }
}
