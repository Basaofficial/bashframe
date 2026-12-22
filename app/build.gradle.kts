plugins { id("com.android.application") }

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.basa.bashframe"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.basa.bashframe"
        minSdk = 21
        targetSdk = 34
        versionCode = runNumber
        versionName = "1.0.$runNumber"
    }
    signingConfigs {
        create("bash") {
            storeFile = file("bashframe.jks")
            storePassword = "bashframe123"
            keyAlias = "bashframe"
            keyPassword = "bashframe123"
        }
    }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("bash") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { checkReleaseBuilds = false; abortOnError = false }
}
