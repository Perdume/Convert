import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.convert.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.convert.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 2
        versionName = "2.0"
        // 엔진(LibreOffice)과 Python 모두 arm64 로만 넣는다 — 요즘 휴대폰은 거의 다 arm64
        ndk { abiFilters += "arm64-v8a" }
    }

    // LibreOffice 엔진은 APK 안의 assets 를 압축되지 않은 상태로만 읽는다 (lo-bootstrap.c)
    androidResources {
        noCompress += ""
    }

    signingConfigs {
        // 릴리스 서명: android/keystore.properties 또는 환경변수 (저장소에 올리지 않음)
        val props = Properties().apply {
            val f = rootProject.file("keystore.properties")
            if (f.exists()) f.inputStream().use { load(it) }
        }
        val storeFile = props.getProperty("storeFile") ?: System.getenv("KEYSTORE_FILE")
        if (storeFile != null) {
            create("release") {
                this.storeFile = file(storeFile)
                storePassword = props.getProperty("storePassword") ?: System.getenv("KEYSTORE_PASSWORD")
                keyAlias = props.getProperty("keyAlias") ?: System.getenv("KEY_ALIAS")
                keyPassword = props.getProperty("keyPassword") ?: System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

chaquopy {
    defaultConfig {
        // 빌드하는 컴퓨터에도 같은 버전의 Python이 있어야 한다 (Chaquopy 요구 사항).
        // 우분투 24.04(WSL·GitHub Actions)의 기본 Python이 3.12 라서 3.12 로 맞춘다.
        version = "3.12"
        pip {
            // 의존성은 아래에 직접 적는다: pyhwp 가 끌어오는 cryptography(배포용 문서 전용)를 빼서 용량을 줄이기 위해
            options("--no-deps")
            // HWP 5.0 → ODT (서버와 같은 엔진). PyPI에는 소스 묶음만 있어 미리 만든 wheel을 쓴다
            install("wheels/pyhwp-0.1b15-py3-none-any.whl")
            install("olefile==0.47")
            install("six==1.17.0")
            install("lxml==5.3.0")
            // --no-deps 라서 lxml·Pillow 가 쓰는 네이티브 라이브러리(.so)도 직접 적어야 한다.
            // 빠지면 기기에서 import 가 실패한다 (android/ci/check_native_deps.py 로 확인).
            install("chaquopy-libxml2==2.9.8")
            install("chaquopy-libxslt==1.1.32")
            install("chaquopy-freetype==2.9.1")
            install("chaquopy-libjpeg==1.5.3")
            install("python-pptx==1.0.2")
            install("XlsxWriter==3.2.0")
            install("python-docx==1.2.0")
            install("python-hwpx==7.1.0")
            install("pillow==11.0.0")
            install("typing_extensions==4.12.2")
        }
        // pyhwp 는 XSL 변환 파일을 실제 파일 경로로 읽는다 → 압축을 풀어 둔다
        extractPackages("hwp5")
        pyc {
            src = true
            pip = true
        }
    }
}

dependencies {
    implementation(project(":lokit"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // 암호 걸린 PDF 풀기·PDF 글자 뽑기 (Apache-2.0)
    // BouncyCastle(약 10MB)은 인증서 기반 PDF 암호에만 쓰여서 뺀다 — 비밀번호 PDF는 안드로이드 내장 암호화로 푼다
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
        exclude(group = "org.bouncycastle")
    }

    testImplementation("junit:junit:4.13.2")
}

// 릴리스 APK를 만든 뒤, Python 패키지가 쓰는 네이티브 라이브러리가 빠지지 않았는지 확인한다.
tasks.register<Exec>("checkPythonNativeDeps") {
    commandLine(
        "python3", rootProject.file("ci/check_native_deps.py").path,
        layout.buildDirectory.file("outputs/apk/release/app-release.apk").get().asFile.path,
    )
}
afterEvaluate {
    tasks.named("assembleRelease") { finalizedBy("checkPythonNativeDeps") }
}
