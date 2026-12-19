plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.clipsaver"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.clipsaver"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    // 매번 같은 키로 서명해야 새 버전을 기존 앱 위에 덮어 설치할 수 있습니다
    signingConfigs {
        create("fixed") {
            storeFile = file("clipsaver.keystore")
            storePassword = "clipsaver"
            keyAlias = "clipsaver"
            keyPassword = "clipsaver"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    // 휴대폰 종류(CPU)별로 APK를 나눠 용량을 줄입니다. 대부분의 최신 폰은 arm64-v8a 입니다.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    // yt-dlp(파이썬)·ffmpeg 실행 파일이 동작하려면 네이티브 라이브러리를 압축 해제해야 합니다.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val ytdl = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdl")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdl")
}
