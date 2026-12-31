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
    signingConfigs {
        create("own") {
            storeFile = file("release.keystore")
            storePassword = "hakrana123"
            keyAlias = "hakrana"
            keyPassword = "hakrana123"
        }
    }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("own") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
}
