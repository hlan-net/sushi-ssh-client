plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val versionCodeOverride = (project.findProperty("versionCode") as String?)?.toIntOrNull()
val versionNameOverride = project.findProperty("versionName") as String?
val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH")
val keystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
val keystoreAlias = System.getenv("ANDROID_KEY_ALIAS")
val keystoreKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")
val hasKeystore = !keystorePath.isNullOrBlank() &&
    !keystorePassword.isNullOrBlank() &&
    !keystoreAlias.isNullOrBlank() &&
    !keystoreKeyPassword.isNullOrBlank()

android {
    namespace = "net.hlan.sushi"
    // Minor API level 1: Compose 1.13 (BOM 2026.11.01) checks AAR metadata for 37.1.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    ndkVersion = "27.0.12077973"

    testBuildType = "minifiedDebug"

    defaultConfig {
        applicationId = "net.hlan.sushi"
        minSdk = 26
        targetSdk = 36
        versionCode = versionCodeOverride ?: 32
        versionName = versionNameOverride ?: "0.11.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val runnerArgPrefix = "android.testInstrumentationRunnerArguments."
        providers.gradlePropertiesPrefixedBy(runnerArgPrefix).get().forEach { (key, value) ->
            testInstrumentationRunnerArguments[key.removePrefix(runnerArgPrefix)] = value
        }
        vectorDrawables {
            useSupportLibrary = true
        }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake { }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keystoreAlias
                keyPassword = keystoreKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // Default debug settings.
        }
        release {
            if (hasKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("minifiedDebug") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("debug")
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "minified-debug-proguard-rules.pro"
            )
            testProguardFiles("test-proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        compose = true
    }

    testOptions {
        unitTests {
            // JVM unit tests exercise classes that log through android.util.Log (e.g.
            // ConversationManager); without this every Log call throws "not mocked".
            isReturnDefaultValues = true
        }
    }

    lint {
        baseline = file("lint-baseline.xml")
    }

    packaging {
        resources {
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/INDEX.LIST"
        }
    }
}


dependencies {
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    // Use maintained JSch fork for modern host key/kex support (OpenSSH 9+/10+).
    implementation("com.github.mwiede:jsch:2.28.10")
    // Bouncy Castle provides Ed25519 on Android API < 33 (JCE lacks EdDSA before API 33).
    // bcprov-ext-jdk18on was discontinued after 1.78.1; ML-KEM merged into bcprov since 1.79.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
    implementation("com.google.api-client:google-api-client-android:2.9.4")
    implementation("com.google.api-client:google-api-client-gson:2.9.4")
    implementation("com.google.http-client:google-http-client-android:2.2.1")
    implementation("com.google.apis:google-api-services-drive:v3-rev20230815-2.0.0")

    val coroutines_version = "1.11.0"
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:$coroutines_version")

    // Compose and ViewModel (ROADMAP.md v0.9.0; rewrite plan §2.3). The BOM pins every
    // androidx.compose.* artifact, so those carry no version of their own.
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    // Instrumented tests run on minifiedDebug, which does not inherit debug's dependencies.
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    "minifiedDebugImplementation"("androidx.compose.ui:ui-test-manifest")

    // Terminal emulator (ConnectBot's Compose terminal over libvterm, Apache-2.0 / MIT).
    implementation("org.connectbot:termlib:0.6.0")

    implementation("com.squareup.moshi:moshi-kotlin:1.15.2")
    implementation("com.google.mlkit:genai-prompt:1.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutines_version")
    // An in-process SSH server, so JVM tests can drive SshClient through JSch's real
    // authentication flow against server configurations no test host has to be set up for.
    testImplementation("org.apache.sshd:sshd-core:2.21.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-contrib:3.7.0")
    // Force 1.3.0 in the main classpath so consistent resolution does not pin it to 1.1.0,
    // which conflicts with the androidTest dependencies (espresso/junit/concurrent-futures-ktx).
    implementation("androidx.concurrent:concurrent-futures:1.3.0")
    androidTestImplementation("androidx.concurrent:concurrent-futures:1.3.0")
    // Pin Guava to the -android flavor on both classpaths. AGP consistent resolution
    // would otherwise pick the -jre flavor for androidTest and break minifiedDebugAndroidTestRuntimeClasspath.
    implementation("com.google.guava:guava:33.8.0-android")
    androidTestImplementation("com.google.guava:guava:33.8.0-android")

}
