plugins { id("com.android.application") }

android {
    namespace = "dev.cameronpak.muser1"
    compileSdk = 36
    buildFeatures { buildConfig = true }
    defaultConfig {
        applicationId = "dev.cameronpak.muser1"
        minSdk = 29
        targetSdk = 34
        versionCode = 30
        versionName = "1.0"
        buildConfigField("boolean", "DEMO", "false")
    }
    // The shared build is the one published under Releases. It stays debuggable because the SDK token
    // is imported with run-as. Its key lives outside the repository; see docs/development.md.
    val sharedStore = providers.gradleProperty("r1.keystore").orNull
    signingConfigs {
        if (sharedStore != null) create("shared") {
            storeFile = file(sharedStore)
            storePassword = providers.gradleProperty("r1.keystorePassword").get()
            keyAlias = providers.gradleProperty("r1.keyAlias").getOrElse("r1")
            keyPassword = providers.gradleProperty("r1.keystorePassword").get()
        }
    }
    buildTypes {
        create("shared") {
            initWith(getByName("debug"))
            if (sharedStore != null) signingConfig = signingConfigs.getByName("shared")
            matchingFallbacks += listOf("debug")
        }
        create("demo") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".demo"
            versionNameSuffix = "-offline-demo"
            buildConfigField("boolean", "DEMO", "true")
            matchingFallbacks += listOf("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.dylibso.chicory:runtime:1.7.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.json:json:20240303")
    testImplementation("com.dylibso.chicory:runtime:1.7.5")
}
