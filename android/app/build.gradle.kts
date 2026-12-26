import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 서명 키 정보: PC에서는 android/keystore.properties (저장소에 올리지 않음), GitHub에서는 Secrets
val keyProps = Properties().also { props ->
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { props.load(it) }
}

android {
    namespace = "com.example.heyjarvis"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.heyjarvis"
        minSdk = 27   // 잠금 화면 위에 띄우기(setShowWhenLocked)에 필요
        targetSdk = 35
        // GitHub에서 빌드할 때마다 번호가 1씩 올라가서, 새 APK가 기존 앱 위에 업데이트로 설치된다
        val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = runNumber
        versionName = "1.0.$runNumber"

        // gradle.properties 의 KAKAO_NATIVE_APP_KEY 를 앱과 매니페스트에 넣는다
        val kakaoKey = (project.findProperty("KAKAO_NATIVE_APP_KEY") as String?)?.trim().orEmpty()
        buildConfigField("String", "KAKAO_NATIVE_APP_KEY", "\"$kakaoKey\"")
        manifestPlaceholders["kakaoScheme"] = "kakao" + kakaoKey.ifEmpty { "none" }
    }
    buildFeatures {
        buildConfig = true
    }

    // 항상 같은 키로 서명해야 새 APK를 지우지 않고 덮어쓸 수 있다 (카카오 키 해시도 바뀌지 않음)
    // 서명 키는 저장소에 올리지 않는다: GitHub에서는 Secrets로 받고, PC에서는 android/keystore.properties 로 읽는다
    val keyPath = System.getenv("KEYSTORE_FILE") ?: keyProps.getProperty("storeFile")
    val keyPass = System.getenv("KEYSTORE_PASSWORD") ?: keyProps.getProperty("password")
    val hasKey = keyPath != null && keyPass != null && file(keyPath).exists()
    signingConfigs {
        create("release") {
            if (hasKey) {
                storeFile = file(keyPath!!)
                storePassword = keyPass
                keyAlias = "heyjarvis"
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasKey) signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // PC에 keystore.properties 가 있으면 같은 키로 서명 → GitHub APK와 서로 덮어쓰기 가능
            if (hasKey) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    // .onnx 모델은 압축하지 않고 그대로 넣는다
    androidResources {
        noCompress += "onnx"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")   // 16KB 페이지 대응
    // 카카오 로그인 + 카카오톡 메시지(나에게 보내기)
    implementation("com.kakao.sdk:v2-user:2.23.3")
    implementation("com.kakao.sdk:v2-talk:2.23.3")
    implementation("com.google.android.gms:play-services-location:21.3.0")   // 활동 인식(차 탑승 감지)
}
