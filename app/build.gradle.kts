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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "1536m"
                it.systemProperty("robolectric.dependency.repo.url", "https://maven.aliyun.com/repository/public")
            }
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
