package com.example.heyjarvis

import android.app.Application
import com.kakao.sdk.common.KakaoSdk

/** 앱이 켜질 때 카카오 SDK를 준비한다 (네이티브 앱 키를 넣었을 때만). */
class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (KakaoMemo.isConfigured) KakaoSdk.init(this, BuildConfig.KAKAO_NATIVE_APP_KEY)
    }
}
