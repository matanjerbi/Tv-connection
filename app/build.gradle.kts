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
    // Trial builds use the throwaway debug key of the build machine; no key is kept in this public repo
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("debug") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
}
