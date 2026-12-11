plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.first_uninteresting_username.purple"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = libs.versions.compileSdkMinor.get().toInt() }
    }

    defaultConfig {
        applicationId = "io.github.first_uninteresting_username.purple"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // Release CI sets PURPLE_VERSION_NAME from the tag (v1.2.3 → 1.2.3).
        versionName = System.getenv("PURPLE_VERSION_NAME") ?: "0.1.0"
        // CI sets this so each debug APK installs over the last one (adb install -r).
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1)
    }

    signingConfigs {
        // Shared, public debug key (tools/signing/debug.keystore, password "android") so every CI
        // debug APK upgrades the previous one in place. Release signing: see below.
        getByName("debug") {
            storeFile = rootProject.file("tools/signing/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // Release key from GitHub secrets (.github/workflows/release.yml writes the keystore to a temp
        // file); never committed. Without it, release builds stay unsigned.
        System.getenv("PURPLE_KEYSTORE")?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = System.getenv("PURPLE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PURPLE_KEY_ALIAS")
                keyPassword = System.getenv("PURPLE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging {
        // kotlin-genai's transitive jars (google-auth/http-client, grpc, opencensus) ship these.
        resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "/META-INF/{AL2.0,LGPL2.1}")
    }
    lint {
        checkDependencies = true
        abortOnError = true
        warningsAsErrors = false
    }
}

dependencies {
    implementation(project(":core:live"))
    implementation(project(":core:audio"))
    implementation(project(":core:vision"))
    implementation(project(":core:tools"))
    implementation(project(":core:t3"))
    implementation(project(":core:data"))
    implementation(project(":feature:sheet"))
    implementation(project(":feature:history"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:onboarding"))
    implementation(project(":a11yservice"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.browser)
    implementation(libs.javascriptengine) // run_code: JavaScriptSandbox (WebView V8, out of process)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit4)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
