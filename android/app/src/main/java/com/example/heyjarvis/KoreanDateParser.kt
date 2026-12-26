package com.example.heyjarvis

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/**
 * 말로 한 한국어 문장에서 날짜·시간을 찾아 빼내고, 남은 글자를 돌려준다.
 * 예) "내일 오후 3시 치과" → 내일 15:00, 남은 글자 "치과"
 *
 * 알아듣는 표현
 *  - 날짜: 오늘·내일·모레·글피, N일 뒤, (이번주/다음주) 월~일요일, N월 N일, N일
 *  - 시간: 새벽·아침·오전·점심·낮·오후·저녁·밤, N시, N시 N분, N시 반, 세 시(한글 숫자), 15:30, N시간 뒤, N분 뒤
 *  - 오전/오후 없이 1~6시는 오후, 7~11시는 오전으로 본다.
 *  - 시간이 없으면 하루 종일 일정이 된다.
 */
data class ParsedWhen(
    val date: LocalDate,
    val time: LocalTime?,       // null이면 하루 종일
    val rest: String,           // 날짜·시간 표현을 뺀 나머지
) {
    val allDay: Boolean get() = time == null
    val start: LocalDateTime? get() = time?.let { date.atTime(it) }
}

object KoreanDateParser {

    private val NATIVE_HOURS = linkedMapOf(
        "열두" to 12, "열한" to 11, "열" to 10, "아홉" to 9, "여덟" to 8, "일곱" to 7,
        "여섯" to 6, "다섯" to 5, "네" to 4, "세" to 3, "두" to 2, "한" to 1,
    )
    private val WEEKDAYS = mapOf(
        '월' to DayOfWeek.MONDAY, '화' to DayOfWeek.TUESDAY, '수' to DayOfWeek.WEDNESDAY,
        '목' to DayOfWeek.THURSDAY, '금' to DayOfWeek.FRIDAY, '토' to DayOfWeek.SATURDAY, '일' to DayOfWeek.SUNDAY,
    )
    private const val P = "(?:은|는|에|에는|날|날에|부터|까지)?"   // 뒤에 붙는 조사

    private val RE_REL_TIME = Regex("(\\d{1,3})\\s*(시간|분)\\s*(?:뒤|후)$P")
    private val RE_REL_DAYS = Regex("(\\d{1,3})\\s*일\\s*(?:뒤|후)$P")
    private val RE_DAY_WORD = Regex("(오늘|내일|모레|글피)$P")
    private val RE_WEEKDAY = Regex("(?:(이번|다음|담|다다음)\\s*주\\s*)?([월화수목금토일])요일$P")
    private val RE_MONTH_DAY = Regex("(\\d{1,2})\\s*월\\s*(\\d{1,2})\\s*일$P")
    private val RE_DAY_ONLY = Regex("(?<![\\d월])(\\d{1,2})\\s*일$P(?![가-힣])")
    private val RE_PERIOD = Regex("(새벽|아침|오전|점심|낮|오후|저녁|밤)$P")
    private val RE_CLOCK = Regex("(\\d{1,2})\\s*:\\s*(\\d{2})$P")
    private val RE_HOUR = Regex("(\\d{1,2})\\s*시(?!간)\\s*(?:(\\d{1,2})\\s*분|(반))?$P")
    private val RE_NATIVE_HOUR = Regex(
        "(?<![가-힣])(${NATIVE_HOURS.keys.joinToString("|")})\\s*시(?!간)\\s*(?:(\\d{1,2})\\s*분|(반))?$P"
    )

    fun parse(text: String, now: LocalDateTime): ParsedWhen {
        var s = " $text "
        val today = now.toLocalDate()
        var date: LocalDate? = null
        var hour: Int? = null
        var minute = 0
        var period: String? = null

        fun cut(re: Regex, onMatch: (MatchResult) -> Unit) {
            re.find(s)?.let { m ->
                onMatch(m)
                s = s.removeRange(m.range).let { it.substring(0, m.range.first) + " " + it.substring(m.range.first) }
            }
        }

        // 1) "3시간 뒤", "30분 뒤" → 지금 기준 정확한 시각
        cut(RE_REL_TIME) { m ->
            val n = m.groupValues[1].toLong()
            val t = if (m.groupValues[2] == "시간") now.plusHours(n) else now.plusMinutes(n)
            date = t.toLocalDate(); hour = t.hour; minute = t.minute; period = "24h"
        }
        // 2) 날짜
        cut(RE_REL_DAYS) { m -> date = today.plusDays(m.groupValues[1].toLong()) }
        cut(RE_DAY_WORD) { m ->
            date = today.plusDays(
                when (m.groupValues[1]) { "오늘" -> 0L; "내일" -> 1L; "모레" -> 2L; else -> 3L }
            )
        }
        cut(RE_WEEKDAY) { m ->
            val dow = WEEKDAYS.getValue(m.groupValues[2][0])
            val thisWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(dow))
            date = when (m.groupValues[1]) {
                "이번" -> thisWeek
                "다음", "담" -> thisWeek.plusWeeks(1)
                "다다음" -> thisWeek.plusWeeks(2)
                else -> today.with(TemporalAdjusters.nextOrSame(dow))
            }
        }
        cut(RE_MONTH_DAY) { m ->
            val mo = m.groupValues[1].toInt(); val d = m.groupValues[2].toInt()
            runCatching { LocalDate.of(today.year, mo, d) }.getOrNull()?.let {
                date = if (it.isBefore(today)) it.plusYears(1) else it
            }
        }
        if (date == null) cut(RE_DAY_ONLY) { m ->
            val d = m.groupValues[1].toInt()
            val thisMonth = runCatching { today.withDayOfMonth(d) }.getOrNull()
            date = when {
                thisMonth == null -> null
                thisMonth.isBefore(today) -> runCatching { today.plusMonths(1).withDayOfMonth(d) }.getOrNull()
                else -> thisMonth
            }
        }
        // 3) 시간
        if (hour == null) {
            cut(RE_PERIOD) { m -> period = m.groupValues[1] }
            cut(RE_CLOCK) { m -> hour = m.groupValues[1].toInt(); minute = m.groupValues[2].toInt() }
            if (hour == null) cut(RE_HOUR) { m ->
                hour = m.groupValues[1].toInt()
                minute = if (m.groupValues[3].isNotEmpty()) 30 else m.groupValues[2].toIntOrNull() ?: 0
            }
            if (hour == null) cut(RE_NATIVE_HOUR) { m ->
                hour = NATIVE_HOURS.getValue(m.groupValues[1])
                minute = if (m.groupValues[3].isNotEmpty()) 30 else m.groupValues[2].toIntOrNull() ?: 0
            }
            // 시간 없이 "저녁 약속"처럼 때만 말한 경우의 기본 시각
            if (hour == null && period != null) {
                hour = when (period) {
                    "새벽" -> 6; "아침" -> 8; "오전" -> 9; "점심", "낮" -> 12
                    "오후" -> 14; "저녁" -> 19; else -> 21
                }
                period = "24h"
            }
        }

        var time: LocalTime? = null
        hour?.let { h0 ->
            var h = h0
            if (period != "24h" && h in 1..12) {
                h = when (period) {
                    "새벽", "아침", "오전" -> if (h == 12) 0 else h
                    "점심", "낮" -> if (h in 1..5) h + 12 else h
                    "오후", "저녁" -> if (h == 12) 12 else h + 12
                    "밤" -> if (h == 12) 0 else if (h <= 4) h else h + 12   // 밤 12시=자정, 밤 2시=새벽 2시
                    else -> if (h in 1..6) h + 12 else h                     // 오전/오후 안 말함
                }
            }
            if (h in 0..23 && minute in 0..59) time = LocalTime.of(h, minute)
        }

        var d = date ?: today
        // 날짜를 안 말했는데 그 시각이 이미 지났으면 내일로
        if (date == null && time != null && !d.atTime(time).isAfter(now)) d = d.plusDays(1)

        val rest = s.replace(Regex("\\s+"), " ").trim()
        return ParsedWhen(d, time, rest)
    }
}
