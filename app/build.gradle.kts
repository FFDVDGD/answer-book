plugins {
    id("com.android.application")
}

android {
    namespace = "com.oracle.probe"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.oracle.probe"
        minSdk = 26
        targetSdk = 29
        versionCode = 1
        versionName = "0.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
