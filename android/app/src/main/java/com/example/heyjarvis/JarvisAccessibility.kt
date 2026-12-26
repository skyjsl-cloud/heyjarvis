package com.example.heyjarvis

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 접근성 서비스: 백그라운드에서도 앱을 띄울 수 있고, 화면의 버튼을 눌러줄 수 있다.
 * 명령으로 연 앱을 벗어나면 다시 호출어 대기를 켠다.
 */
class JarvisAccessibility : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastPkg: String? = null
    private var openedPkg: String? = null   // 호출어 명령으로 연 앱

    val openedAppInFront: Boolean
        get() = openedPkg != null && lastPkg == openedPkg

    override fun onServiceConnected() {
        instance = this
    }

    fun openApp(pkg: String, clickVoice: Boolean) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Log.e(WakeService.TAG, "앱이 설치되어 있지 않음: $pkg")
            WakeService.instance?.startWake()
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        openedPkg = pkg
        if (clickVoice) tryClickVoice(pkg, 0)
    }

    /** 화면이 꺼져 있거나 잠겨 있을 때: 잠금 해제 화면을 먼저 띄우고, 풀리면 앱을 연다 */
    fun openViaUnlock(pkg: String, clickVoice: Boolean) {
        startActivity(UnlockActivity.intent(this, pkg, clickVoice))
    }

    // 앱이 뜨는 시간을 고려해 0.5초 간격으로 최대 12번(6초) 음성 모드 버튼을 찾는다
    private fun tryClickVoice(pkg: String, attempt: Int) {
        handler.postDelayed({
            val root = rootInActiveWindow
            val button = if (root?.packageName == pkg) findVoice(root) else null
            when {
                button != null -> click(button)
                attempt < 12 -> tryClickVoice(pkg, attempt + 1)
                else -> {
                    Log.w(WakeService.TAG, "음성 버튼을 못 찾음. 화면의 버튼 이름 목록:")
                    root?.let { dumpLabels(it) }
                }
            }
        }, 500)
    }

    private fun findVoice(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val label = "${node.contentDescription ?: ""} ${node.text ?: ""}"
        if (VOICE_LABELS.any { label.contains(it, ignoreCase = true) }) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child -> findVoice(child)?.let { return it } }
        }
        return null
    }

    private fun click(node: AccessibilityNodeInfo) {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null && !cur.isClickable) cur = cur.parent
        cur?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Log.i(WakeService.TAG, "음성 버튼 클릭: ${node.contentDescription ?: node.text}")
    }

    private fun dumpLabels(node: AccessibilityNodeInfo) {
        val label = node.contentDescription ?: node.text
        if (!label.isNullOrBlank()) Log.w(WakeService.TAG, "  - $label")
        for (i in 0 until node.childCount) node.getChild(i)?.let { dumpLabels(it) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        // 키보드·상단바는 화면 전환으로 치지 않음
        if (pkg == "com.android.systemui" || pkg.contains("honeyboard") || pkg.contains("inputmethod")) return
        if (pkg == lastPkg) return

        if (openedPkg != null && lastPkg == openedPkg) {
            openedPkg = null
            WakeService.instance?.startWake()   // 연 앱을 떠나면 다시 호출어 대기
        }
        lastPkg = pkg
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    companion object {
        var instance: JarvisAccessibility? = null
        // Claude 음성 모드 버튼 이름. 실제 이름이 다르면 맨 앞에 추가 (Logcat에 목록이 찍힘)
        val VOICE_LABELS = listOf("음성 모드", "Voice mode", "음성", "voice")
    }
}
