plugins { id("com.android.application") }

android {
    namespace = "com.matan.hakrana"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.matan.hakrana"
        minSdk = 29
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }
    // The signing key lives only in the repository's Actions secrets. Without it, the machine's debug key is used.
    val key = System.getenv("SIGNING_KEYSTORE") ?: ""
    if (key.isNotEmpty()) signingConfigs {
        create("own") {
            storeFile = file(key)
            storePassword = System.getenv("SIGNING_PASSWORD")
            keyAlias = "hakrana"
            keyPassword = System.getenv("SIGNING_PASSWORD")
        }
    }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName(if (key.isNotEmpty()) "own" else "debug") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
}
