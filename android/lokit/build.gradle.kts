// LibreOffice 엔진 연결부(LibreOfficeKit).
// 엔진 자체(.so 와 데이터)는 앱에 넣지 않는다 — 처음 실행할 때 엔진 팩을 내려받아 쓴다.
// 엔진 소스: https://github.com/Perdume/Converter-Core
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
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
