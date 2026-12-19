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
        // The key lives only in the repository secrets (see build.yml), never in the repository.
        create("release") {
            val ks = System.getenv("GB_KEYSTORE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("GB_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("GB_KEY_ALIAS") ?: "gbmeteo"
                keyPassword = System.getenv("GB_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            if (System.getenv("GB_KEYSTORE") != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies { implementation("androidx.webkit:webkit:1.11.0") }
