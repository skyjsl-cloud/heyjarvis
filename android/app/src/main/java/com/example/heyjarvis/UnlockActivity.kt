package com.example.heyjarvis

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.WindowManager

/**
 * 화면이 꺼져 있거나 잠겨 있을 때 명령을 알아들으면 잠깐 뜨는 투명 화면.
 * 화면을 켜고 잠금 해제를 요청한 뒤, 풀리면 명령한 앱을 연다.
 * - 밀어서 잠금 해제: 바로 풀린다.
 * - 지문·PIN·패턴: 잠금 해제 창이 뜨고, 사용자가 풀면 앱이 열린다 (보안상 앱이 대신 풀 수는 없다).
 */
class UnlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val pkg = intent.getStringExtra(EXTRA_PKG)
        val clickVoice = intent.getBooleanExtra(EXTRA_CLICK_VOICE, false)
        if (pkg == null) { finish(); return }

        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) {
            openTarget(pkg, clickVoice)
            return
        }
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                Log.i(WakeService.TAG, "잠금 해제됨 → $pkg 열기")
                openTarget(pkg, clickVoice)
            }
            override fun onDismissCancelled() {
                Log.i(WakeService.TAG, "잠금 해제 취소")
                giveUp()
            }
            override fun onDismissError() {
                Log.w(WakeService.TAG, "잠금 해제 요청 실패")
                giveUp()
            }
        })
    }

    private fun openTarget(pkg: String, clickVoice: Boolean) {
        val a11y = JarvisAccessibility.instance
        if (a11y != null) {
            a11y.openApp(pkg, clickVoice)
        } else {
            packageManager.getLaunchIntentForPackage(pkg)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(it)
            }
        }
        finish()
    }

    private fun giveUp() {
        WakeService.instance?.startWake()
        finish()
    }

    companion object {
        private const val EXTRA_PKG = "pkg"
        private const val EXTRA_CLICK_VOICE = "clickVoice"

        fun intent(ctx: Context, pkg: String, clickVoice: Boolean): Intent =
            Intent(ctx, UnlockActivity::class.java)
                .putExtra(EXTRA_PKG, pkg)
                .putExtra(EXTRA_CLICK_VOICE, clickVoice)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
