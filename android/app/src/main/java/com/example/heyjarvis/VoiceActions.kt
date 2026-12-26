package com.example.heyjarvis

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** "헤이 자비스" 뒤에 말한 문장이 메모·일정 추가인지 판단한 결과 */
sealed class VoiceAction {
    data class AddMemo(val text: String) : VoiceAction()
    data class AddEvent(val title: String, val date: LocalDate, val time: LocalTime?) : VoiceAction() {
        val allDay: Boolean get() = time == null
        val start: LocalDateTime? get() = time?.let { date.atTime(it) }
    }
}

/**
 * 말한 문장을 메모·일정 추가 명령으로 풀어 본다. 해당하지 않으면 null (→ 앱 열기 명령으로 넘어감).
 *  - "일정 내일 오후 3시 치과", "내일 3시 치과 일정 추가해줘" → 일정
 *  - "메모 우유 사기", "우유 사기 메모해줘", "적어줘 주차 B2" → 메모
 *  - "메모 열어줘", "캘린더 열어"처럼 내용이 없으면 null
 */
object VoiceActions {
    private val CAL_TRIGGERS = listOf("일정", "캘린더", "스케줄", "스케쥴", "달력")
    private val MEMO_TRIGGERS = listOf("메모", "적어", "기록")

    // 트리거 단어 뒤에 붙거나 문장 앞뒤에 오는 군말 (예: 메모"해줘", 일정"에", "추가해 줘")
    private val FILLER = Regex(
        "^(장|장에|에|에다|에다가|를|을|으로|로|좀|하나)?" +
            "(추가|등록|저장|기록|입력|넣어|잡아|남겨|적어|만들어|해)?" +
            "(해|해줘|줘|주세요|해주세요|줄래|줄래요|해줄래|요|봐|해봐|할게|하기|좀)?$"
    )
    private val OPEN_WORDS = Regex("^(열어|열기|열어줘|열어봐|열어주세요|켜|켜줘|실행|실행해|실행해줘|보여|보여줘|띄워|띄워줘|봐|볼래)$")

    fun parse(text: String, now: LocalDateTime): VoiceAction? {
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
        if (tokens.isEmpty()) return null

        val isCal = removeTriggers(tokens, CAL_TRIGGERS)
        val isMemo = !isCal && removeTriggers(tokens, MEMO_TRIGGERS)
        if (!isCal && !isMemo) return null
        trimFillers(tokens)
        // 남은 게 없거나 "열어줘" 같은 말뿐이면 앱 열기 명령
        if (tokens.isEmpty() || tokens.all { OPEN_WORDS.matches(it) || FILLER.matches(it) }) return null

        return if (isCal) {
            val w = KoreanDateParser.parse(tokens.joinToString(" "), now)
            val titleTokens = w.rest.split(" ").filter { it.isNotEmpty() }.toMutableList()
            trimFillers(titleTokens)
            VoiceAction.AddEvent(titleTokens.joinToString(" ").ifEmpty { "일정" }, w.date, w.time)
        } else {
            VoiceAction.AddMemo(tokens.joinToString(" "))
        }
    }

    /** 트리거로 시작하고 나머지가 군말뿐인 낱말을 지운다. 하나라도 지웠으면 true */
    private fun removeTriggers(tokens: MutableList<String>, triggers: List<String>): Boolean {
        var found = false
        val iter = tokens.listIterator()
        while (iter.hasNext()) {
            val t = iter.next()
            val trig = triggers.firstOrNull { t.startsWith(it) } ?: continue
            if (FILLER.matches(t.removePrefix(trig))) { iter.remove(); found = true }
        }
        return found
    }

    /** 문장 앞뒤의 군말("추가해줘", "좀", "에")을 지운다 */
    private fun trimFillers(tokens: MutableList<String>) {
        while (tokens.isNotEmpty() && FILLER.matches(tokens.last())) tokens.removeAt(tokens.lastIndex)
        while (tokens.isNotEmpty() && FILLER.matches(tokens.first())) tokens.removeAt(0)
    }

    /** 음성 안내용 날짜 표현: "내일 오후 3시", "10월 31일 금요일 저녁 7시 30분" */
    fun describe(date: LocalDate, time: LocalTime?, today: LocalDate): String {
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, date)
        val dayText = when (days) {
            0L -> "오늘"; 1L -> "내일"; 2L -> "모레"
            else -> "${date.monthValue}월 ${date.dayOfMonth}일 " +
                "일월화수목금토"[date.dayOfWeek.value % 7] + "요일"
        }
        if (time == null) return dayText
        val h = time.hour
        val part = when { h < 6 -> "새벽"; h < 12 -> "오전"; h < 18 -> "오후"; else -> "저녁" }
        val h12 = if (h % 12 == 0) 12 else h % 12
        val min = if (time.minute == 0) "" else if (time.minute == 30) " 반" else " ${time.minute}분"
        return "$dayText $part ${h12}시$min"
    }
}
