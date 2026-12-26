package com.example.heyjarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 말할 단어 목록 → 열 앱. clickVoice = 연 다음 음성 모드 버튼까지 누를지 (Claude용) */
data class Command(val words: List<String>, val pkg: String, val clickVoice: Boolean = false)

/** 설정 화면에서 만든 명령어 목록을 폰에 저장하고 불러온다. */
object CommandStore {
    private const val PREF = "commands"
    private const val KEY = "list"

    // 처음 설치했을 때 쓰는 기본 명령. 위에서부터 먼저 맞는 것을 연다.
    val DEFAULTS = listOf(
        Command(listOf("클로드", "claude"), "com.anthropic.claude", clickVoice = true),
        Command(listOf("카카오", "카톡"), "com.kakao.talk"),
        Command(listOf("메모", "킵"), "com.google.android.keep"),
    )

    fun load(ctx: Context): List<Command> {
        val json = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return DEFAULTS
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Command(
                o.getString("words").split(",").map { it.trim() }.filter { it.isNotEmpty() },
                o.getString("pkg"),
                o.optBoolean("clickVoice", false)
            )
        }
    }

    fun save(ctx: Context, list: List<Command>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(JSONObject().apply {
                put("words", c.words.joinToString(","))
                put("pkg", c.pkg)
                put("clickVoice", c.clickVoice)
            })
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    /** 받아 적은 문장들 중에 명령 단어가 들어 있으면 그 명령을 돌려준다 (띄어쓰기 무시). */
    fun match(ctx: Context, texts: List<String>): Command? {
        val spoken = texts.joinToString(" ").replace(" ", "")
        return load(ctx).firstOrNull { c ->
            c.words.any { w -> w.isNotBlank() && spoken.contains(w.replace(" ", ""), ignoreCase = true) }
        }
    }
}
