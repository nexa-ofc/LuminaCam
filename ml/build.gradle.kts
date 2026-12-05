plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.luminacam.ml"
    compileSdk = 35
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    api(libs.litert.core)
    api(libs.litert.gpu)
    api(libs.litert.gpu-api)
    api(libs.litert.support)
    api(libs.mediapipe.vision)
    api(libs.zxing.core)
    implementation(libs.kotlinx.coroutines.android)
}
