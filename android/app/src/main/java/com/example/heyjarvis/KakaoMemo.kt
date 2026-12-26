package com.example.heyjarvis

import android.app.Activity
import android.content.Context
import android.util.Log
import com.kakao.sdk.auth.AuthApiClient
import com.kakao.sdk.auth.model.OAuthToken
import com.kakao.sdk.common.model.ClientError
import com.kakao.sdk.common.model.ClientErrorCause
import com.kakao.sdk.common.util.Utility
import com.kakao.sdk.talk.TalkApiClient
import com.kakao.sdk.template.model.Link
import com.kakao.sdk.template.model.TextTemplate
import com.kakao.sdk.user.UserApiClient

/**
 * 메모를 카카오톡 "나와의 채팅"으로 보낸다 (카카오 공식 '나에게 보내기').
 * 한 번 로그인해 두면 이후에는 화면이 꺼져 있어도 터치 없이 보내진다.
 * 로그인 정보는 카카오 SDK가 폰 안에 보관하고 필요할 때 알아서 연장한다.
 */
object KakaoMemo {
    private const val SCOPE = "talk_message"
    private const val PREF = "settings"
    private const val KEY_ON = "kakaoMemoOn"

    /** gradle.properties 에 네이티브 앱 키를 넣었는지 */
    val isConfigured: Boolean get() = BuildConfig.KAKAO_NATIVE_APP_KEY.isNotBlank()

    fun keyHash(ctx: Context): String = Utility.getKeyHash(ctx)

    fun isLoggedIn(): Boolean = isConfigured && AuthApiClient.instance.hasToken()

    /** 메모를 카톡으로도 보낼지 (설정 화면 스위치) */
    fun isOn(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_ON, true)

    fun setOn(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
    }

    /** 카카오톡 앱으로 로그인(안 되면 카카오 계정), 이어서 '메시지 전송' 동의까지 받는다 */
    fun login(activity: Activity, done: (ok: Boolean, message: String) -> Unit) {
        if (!isConfigured) { done(false, "gradle.properties 에 카카오 네이티브 앱 키를 먼저 넣어 주세요"); return }
        val afterLogin: (OAuthToken?, Throwable?) -> Unit = { token, error ->
            if (error != null) {
                Log.e(WakeService.TAG, "카카오 로그인 실패", error)
                done(false, "로그인 실패: ${error.message}")
            } else if (token != null) {
                askMessageConsent(activity, done)
            }
        }
        val users = UserApiClient.instance
        if (users.isKakaoTalkLoginAvailable(activity)) {
            users.loginWithKakaoTalk(activity) { token, error ->
                if (error is ClientError && error.reason == ClientErrorCause.Cancelled) {
                    done(false, "로그인을 취소했어요")
                } else if (error != null) {
                    users.loginWithKakaoAccount(activity, callback = afterLogin)   // 카톡 로그인이 안 되면 계정으로
                } else {
                    afterLogin(token, null)
                }
            }
        } else {
            users.loginWithKakaoAccount(activity, callback = afterLogin)
        }
    }

    /** '카카오톡 메시지 전송' 항목에 아직 동의하지 않았으면 동의 화면을 띄운다 */
    private fun askMessageConsent(activity: Activity, done: (Boolean, String) -> Unit) {
        UserApiClient.instance.scopes(listOf(SCOPE)) { info, error ->
            val agreed = error == null && info?.scopes?.any { it.id == SCOPE && it.agreed } == true
            if (agreed) {
                done(true, "카카오톡 연결 완료")
                return@scopes
            }
            UserApiClient.instance.loginWithNewScopes(activity, listOf(SCOPE)) { _, err ->
                if (err != null) {
                    Log.e(WakeService.TAG, "메시지 전송 동의 실패", err)
                    done(false, "'카카오톡 메시지 전송' 동의가 필요해요. 카카오 개발자 사이트의 동의항목 설정을 확인해 주세요")
                } else {
                    done(true, "카카오톡 연결 완료")
                }
            }
        }
    }

    fun logout(done: () -> Unit) {
        if (!isConfigured) { done(); return }
        UserApiClient.instance.logout { done() }
    }

    /** 내 카톡 '나와의 채팅'으로 글을 보낸다. 200자를 넘으면 잘라 보낸다. */
    fun send(text: String, done: (ok: Boolean) -> Unit) {
        if (!isLoggedIn()) { done(false); return }
        val body = if (text.length > 200) text.take(197) + "..." else text
        val template = TextTemplate(
            text = body,
            link = Link(webUrl = "https://www.kakao.com", mobileWebUrl = "https://www.kakao.com"),
        )
        TalkApiClient.instance.sendDefaultMemo(template) { error ->
            if (error != null) Log.e(WakeService.TAG, "카톡 나에게 보내기 실패", error)
            else Log.i(WakeService.TAG, "카톡 나에게 보내기 성공")
            done(error == null)
        }
    }
}
