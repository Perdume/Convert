// LibreOffice 엔진(LibreOfficeKit) 모듈.
// jniLibs/ 와 assets/ 는 mobile-engine/stage.py 가 LibreOffice 빌드 결과에서 채운다.
// 둘 다 비어 있으면 "엔진 없는 APK"가 만들어지고, 앱은 실행 시 엔진이 없다고 안내한다.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.convert.lokit"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += "arm64-v8a" }   // 엔진은 arm64 전용으로 빌드한다
    }

    // 엔진(lo-bootstrap)은 APK 안의 assets 를 '압축 안 됨(STORE)' 상태로만 읽는다.
    androidResources {
        noCompress += ""
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
