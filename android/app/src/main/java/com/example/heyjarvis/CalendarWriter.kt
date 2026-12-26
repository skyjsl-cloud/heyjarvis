package com.example.heyjarvis

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * 폰 캘린더(삼성 캘린더·구글 캘린더 모두 같은 저장소를 씀)에 일정을 바로 넣는다.
 * 터치 없이, 잠금 상태에서도 된다.
 */
object CalendarWriter {
    data class Cal(val id: Long, val name: String, val account: String, val primary: Boolean)

    enum class Result { OK, NO_PERMISSION, NO_CALENDAR, FAILED }

    private const val PREF = "settings"
    private const val KEY_CAL = "calendarId"

    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** 일정을 쓸 수 있는 캘린더 목록 */
    fun list(ctx: Context): List<Cal> {
        if (!hasPermission(ctx)) return emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}" +
            " AND ${CalendarContract.Calendars.VISIBLE} = 1"
        val out = mutableListOf<Cal>()
        ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, selection, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Cal(c.getLong(0), c.getString(1) ?: "캘린더", c.getString(2) ?: "", c.getInt(3) == 1)
            }
        }
        return out
    }

    /** 설정에서 고른 캘린더, 없으면 기본(주) 캘린더 */
    fun chosen(ctx: Context): Cal? {
        val all = list(ctx)
        val saved = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong(KEY_CAL, -1L)
        return all.firstOrNull { it.id == saved }
            ?: all.firstOrNull { it.primary && it.account.contains("@") }
            ?: all.firstOrNull { it.primary }
            ?: all.firstOrNull()
    }

    fun choose(ctx: Context, id: Long) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putLong(KEY_CAL, id).apply()
    }

    fun insert(ctx: Context, e: VoiceAction.AddEvent): Result {
        if (!hasPermission(ctx)) return Result.NO_PERMISSION
        val cal = chosen(ctx) ?: return Result.NO_CALENDAR
        val zone = ZoneId.systemDefault()
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, cal.id)
            put(CalendarContract.Events.TITLE, e.title)
            val start = e.start
            if (start == null) {
                // 하루 종일 일정은 UTC 자정 기준으로 넣어야 한다
                put(CalendarContract.Events.ALL_DAY, 1)
                put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
                put(CalendarContract.Events.DTSTART, e.date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
                put(CalendarContract.Events.DTEND, e.date.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
            } else {
                put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
                put(CalendarContract.Events.DTSTART, start.atZone(zone).toInstant().toEpochMilli())
                put(CalendarContract.Events.DTEND, start.plusHours(1).atZone(zone).toInstant().toEpochMilli())
            }
        }
        return try {
            val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return Result.FAILED
            if (e.start != null) {
                // 30분 전 알림
                val eventId = uri.lastPathSegment?.toLongOrNull()
                if (eventId != null) {
                    ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
                        put(CalendarContract.Reminders.EVENT_ID, eventId)
                        put(CalendarContract.Reminders.MINUTES, 30)
                        put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                    })
                }
            }
            Log.i(WakeService.TAG, "일정 추가: ${e.title} ${e.date} ${e.time ?: "종일"} → ${cal.name}")
            Result.OK
        } catch (ex: Exception) {
            Log.e(WakeService.TAG, "일정 추가 실패", ex)
            Result.FAILED
        }
    }
}
