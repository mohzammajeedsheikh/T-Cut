plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.tcut.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.tcut.app"
        minSdk = 29
        targetSdk = 34
        versionCode = 5
        versionName = "1.0"
    }
    signingConfigs {
        getByName("debug") {
            storeFile = file("tcut.p12")
            storeType = "pkcs12"
            storePassword = "tcutdebug"
            keyAlias = "tcut"
            keyPassword = "tcutdebug"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    val media3 = "1.4.1"
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-transformer:$media3")
    implementation("androidx.media3:media3-effect:$media3")
    implementation("androidx.media3:media3-common:$media3")
    implementation("com.google.guava:guava:33.2.1-android")
}
