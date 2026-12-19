plugins { id("com.android.application") }
android {
    namespace = "it.gbmeteo.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "it.gbmeteo.app"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }
    signingConfigs {
        getByName("debug") {
            // In GitHub Actions the key comes from the repository secrets (see build.yml); otherwise the committed one.
            storeFile = file(System.getenv("GB_KEYSTORE") ?: "gbmeteo.keystore")
            storePassword = System.getenv("GB_KEYSTORE_PASSWORD") ?: "gbmeteo"
            keyAlias = System.getenv("GB_KEY_ALIAS") ?: "gbmeteo"
            keyPassword = System.getenv("GB_KEYSTORE_PASSWORD") ?: "gbmeteo"
        }
    }
    buildTypes {
        getByName("release") { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("debug") }
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies { implementation("androidx.webkit:webkit:1.11.0") }
