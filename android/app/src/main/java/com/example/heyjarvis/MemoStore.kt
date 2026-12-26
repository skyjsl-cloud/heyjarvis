package com.example.heyjarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 음성으로 받아 적은 메모를 폰 안에 저장한다 (최신이 맨 위). */
object MemoStore {
    data class Memo(val text: String, val time: Long)

    private const val PREF = "memos"
    private const val KEY = "list"

    fun load(ctx: Context): List<Memo> {
        val json = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Memo(o.getString("text"), o.optLong("time", 0L))
        }
    }

    fun add(ctx: Context, text: String) {
        save(ctx, listOf(Memo(text, System.currentTimeMillis())) + load(ctx))
    }

    fun save(ctx: Context, list: List<Memo>) {
        val arr = JSONArray()
        list.forEach { m -> arr.put(JSONObject().apply { put("text", m.text); put("time", m.time) }) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
