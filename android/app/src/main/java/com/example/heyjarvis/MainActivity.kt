package com.example.heyjarvis

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.provider.MediaStore
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 권한·시작 버튼, 상태 표시, 명령어 설정을 한 화면에 모은 설정 화면 */
class MainActivity : AppCompatActivity() {
    private lateinit var box: LinearLayout
    private lateinit var listBox: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var memoBox: LinearLayout
    private var shownAction = ""
    private var calButton: Button? = null
    private lateinit var kakaoStatus: TextView
    private lateinit var kakaoSwitch: CheckBox
    private var pickedPkg: String? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 96)
        }

        // ── 상태 ──
        statusText = TextView(this).apply { textSize = 15f; setPadding(0, 0, 0, 24) }
        box.addView(statusText)

        // ── 권한·시작 ──
        addButton("1. 마이크·알림·캘린더 권한 허용") {
            val perms = mutableListOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR,
            )
            if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1)
        }
        addButton("2. 접근성 설정 열기 (헤이 자비스 자동 실행 켜기)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        addButton("3. 호출어 대기 시작") {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                toast("먼저 마이크 권한을 허용해 주세요")
            } else {
                ContextCompat.startForegroundService(this, Intent(this, WakeService::class.java))
            }
        }
        addButton("대기 중지") {
            stopService(Intent(this, WakeService::class.java))
        }

        // ── 민감도 ──
        addTitle("민감도")
        val thresholdLabel = TextView(this)
        box.addView(thresholdLabel)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        WakeService.threshold = prefs.getFloat("threshold", 0.5f)
        fun showThreshold() {
            thresholdLabel.text = "기준 점수 %.2f (낮을수록 잘 반응, 높을수록 오작동 적음)".format(WakeService.threshold)
        }
        showThreshold()
        box.addView(SeekBar(this).apply {
            max = 80   // 0.10 ~ 0.90
            progress = ((WakeService.threshold - 0.1f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    WakeService.threshold = 0.1f + p / 100f
                    prefs.edit().putFloat("threshold", WakeService.threshold).apply()
                    showThreshold()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        })

        // ── 호출어 바꾸기 ──
        addTitle("호출어")
        WakeService.loadWakeSettings(this)
        box.addView(TextView(this).apply {
            text = "기본은 \"Hey Jarvis\"(영어 발음, 화면이 꺼져 있어도 들음)예요.\n" +
                "\"직접 정한 호출어\"를 켜면 아래 칸에 쓴 말로 부를 수 있어요. 한국어도 돼요(예: 자비스야, 비서야).\n" +
                "쉼표로 여러 개 넣을 수 있고, \"자비스 카카오톡 열어줘\"처럼 한 번에 말해도 돼요.\n" +
                "이 방식은 휴대폰의 한국어 음성 인식을 써서 더 잘 알아듣지만, 배터리를 더 쓰고 화면이 켜져 있을 때 잘 돼요."
        })
        val customWakeCheck = CheckBox(this).apply {
            text = "직접 정한 호출어 쓰기"
            isChecked = WakeService.customWakeOn
        }
        box.addView(customWakeCheck)
        val wakeInput = EditText(this).apply {
            hint = "호출어 (예: 자비스야, 비서야)"
            setText(prefs.getString("customWake", WakeService.DEFAULT_CUSTOM_WAKE))
        }
        box.addView(wakeInput)
        addButton("호출어 저장") {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(wakeInput.windowToken, 0)
            val words = WakeService.parseWakeWords(wakeInput.text.toString())
            if (customWakeCheck.isChecked && words.isEmpty()) { toast("호출어를 한 개 이상 써 주세요"); return@addButton }
            val joined = words.joinToString(", ")
            WakeService.applyWakeSettings(this, customWakeCheck.isChecked, joined)
            toast(if (customWakeCheck.isChecked) "이제 \"${words.first()}\"(으)로 불러 보세요" else "기본 \"Hey Jarvis\"로 돌아갔어요")
        }

        // ── 운전할 때만 듣기 ──
        addTitle("운전할 때만 자동으로 듣기")
        DriveMonitor.load(this)
        box.addView(TextView(this).apply {
            text = "켜 두면 평소엔 마이크·GPS를 모두 끄고 절전해요.\n" +
                "휴대폰 활동 인식이 \"차에 탔다\"고 알려 주면(보통 출발 후 1~2분) GPS로 속도를 보고, 아래 속도를 넘으면 \"운전 중이네요\" 하고 호출어 듣기를 켜요.\n" +
                "멈춘 채로 아래 시간이 지나면 다시 끄고 절전해요(신호 대기처럼 잠깐 멈춘 건 괜찮아요).\n" +
                "3번 버튼으로 대기를 시작해 둔 상태여야 하고, 위치·신체 활동 권한이 필요해요."
        })
        val driveCheck = CheckBox(this).apply {
            text = "차가 달리면 자동으로 켜고, 멈추면 끄기"
            isChecked = DriveMonitor.enabled
        }
        box.addView(driveCheck)
        val kmhInput = EditText(this).apply {
            hint = "켜질 속도 (km/h)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(DriveMonitor.startKmh.toString())
        }
        box.addView(TextView(this).apply { text = "켜질 속도 (km/h)" })
        box.addView(kmhInput)
        val minInput = EditText(this).apply {
            hint = "멈춘 뒤 꺼질 시간 (분)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(DriveMonitor.stopMinutes.toString())
        }
        box.addView(TextView(this).apply { text = "멈춘 뒤 꺼질 시간 (분)" })
        box.addView(minInput)
        addButton("운전 설정 저장") {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(minInput.windowToken, 0)
            val kmh = kmhInput.text.toString().toIntOrNull()?.coerceIn(5, 150) ?: DriveMonitor.DEFAULT_START_KMH
            val minutes = minInput.text.toString().toIntOrNull()?.coerceIn(1, 60) ?: DriveMonitor.DEFAULT_STOP_MINUTES
            if (driveCheck.isChecked && (!DriveMonitor.hasPermission(this) || !VehicleDetector.hasPermission(this))) {
                val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= 29) perms += Manifest.permission.ACTIVITY_RECOGNITION
                ActivityCompat.requestPermissions(this, perms.toTypedArray(), 2)
                toast("위치(정확한 위치, 앱 사용 중에만)와 신체 활동 권한을 허용한 뒤 저장을 한 번 더 눌러 주세요")
                return@addButton
            }
            kmhInput.setText(kmh.toString()); minInput.setText(minutes.toString())
            WakeService.applyDriveSettings(this, driveCheck.isChecked, kmh, minutes)
            toast(when {
                !driveCheck.isChecked -> "운전 자동 모드를 껐어요. 계속 들어요"
                WakeService.instance == null -> "저장했어요. 3번 버튼으로 대기를 시작해 주세요"
                else -> "${kmh}km/h 넘으면 켜지고, ${minutes}분 멈추면 꺼져요"
            })
        }

        addButton("시험: 차에 탄 것처럼 속도 확인 시작") {
            if (WakeService.instance == null || !DriveMonitor.enabled) { toast("운전 자동 모드를 켜고 대기를 시작해 주세요"); return@addButton }
            WakeService.simulateVehicle()
            toast("GPS 속도 확인을 시작했어요. 차로 달리면 켜지고, 그대로면 30분 뒤 절전으로 돌아가요")
        }

        // ── 마이크 소리 저장 (확인용) ──
        addButton("최근 5초 마이크 소리를 다운로드 폴더에 저장") {
            if (Build.VERSION.SDK_INT < 29) { toast("안드로이드 10 이상에서만 돼요"); return@addButton }
            try {
                val name = "heyjarvis_mic_${System.currentTimeMillis() / 1000}.wav"
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("저장 위치를 만들지 못함")
                contentResolver.openOutputStream(uri)?.use { it.write(WakeService.recentAudioWav()) }
                toast("다운로드 폴더에 $name 저장했어요")
            } catch (e: Exception) {
                toast("저장 실패: ${e.message}")
            }
        }

        // ── 마이크 방식 ──
        WakeService.micMode = prefs.getInt("micMode", WakeService.MIC_DEFAULT)
        lateinit var micButton: Button
        micButton = addButton("마이크 방식: ${WakeService.MIC_NAMES[WakeService.micMode]} (누르면 바뀜)") {
            val next = (WakeService.micMode + 1) % WakeService.MIC_NAMES.size
            prefs.edit().putInt("micMode", next).apply()
            WakeService.changeMicMode(next)
            micButton.text = "마이크 방식: ${WakeService.MIC_NAMES[next]} (누르면 바뀜)"
            toast("${WakeService.MIC_NAMES[next]}(으)로 바꿨어요. \"헤이 자비스\"로 시험해 보세요")
        }

        // ── 명령어 목록 ──
        addTitle("명령어 설정")
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(listBox)
        addButton("기본값으로 되돌리기") {
            CommandStore.save(this, CommandStore.DEFAULTS)
            refreshList()
        }

        // ── 새 명령 추가 ──
        addTitle("새 명령 추가")
        val wordInput = EditText(this).apply { hint = "말할 단어 (여러 개는 쉼표로: 지도,네비)" }
        box.addView(wordInput)
        lateinit var pickButton: Button
        pickButton = addButton("열 앱 선택") {
            showAppPicker { pkg, name ->
                pickedPkg = pkg
                pickButton.text = "열 앱: $name"
            }
        }
        val voiceCheck = CheckBox(this).apply { text = "연 다음 음성 모드 버튼 누르기 (Claude용)" }
        box.addView(voiceCheck)
        addButton("추가") {
            val words = wordInput.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val pkg = pickedPkg
            if (words.isEmpty() || pkg == null) {
                toast("단어와 열 앱을 모두 정해 주세요")
            } else {
                CommandStore.save(this, CommandStore.load(this) + Command(words, pkg, voiceCheck.isChecked))
                wordInput.setText("")
                pickedPkg = null
                pickButton.text = "열 앱 선택"
                voiceCheck.isChecked = false
                refreshList()
                toast("추가했어요")
            }
        }

        // ── 말로 일정 넣기 ──
        addTitle("말로 일정 넣기")
        box.addView(TextView(this).apply {
            text = "\"헤이 자비스\" 뒤에 \"일정\"을 넣어 말하면 캘린더에 바로 들어가요.\n" +
                "예) 일정 내일 오후 3시 치과 / 다음주 월요일 9시 반 회의 일정 추가해줘 / 일정 15일 아빠 생신\n" +
                "시간을 안 말하면 하루 종일 일정, 오전·오후를 안 말하면 1~6시는 오후로 넣어요. 시간 있는 일정은 30분 전에 알려 줘요."
        })
        calButton = addButton("일정 넣을 캘린더 고르기") { showCalendarPicker { calButton?.text = it } }

        // ── 말로 메모하기 ──
        addTitle("메모")
        box.addView(TextView(this).apply {
            text = "\"헤이 자비스\" 뒤에 \"메모\"를 넣어 말하면 여기에 저장돼요. 예) 메모 우유 사기 / 주차 B2 메모해줘\n" +
                "\"공유\"를 누르면 Keep·삼성 노트·카톡으로 보낼 수 있어요. \"메모 열어줘\"처럼 내용 없이 말하면 Keep이 열려요."
        })
        memoBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(memoBox)

        // ── 카카오톡 나에게 보내기 ──
        addTitle("카카오톡 나에게 보내기")
        kakaoStatus = TextView(this).apply { textSize = 15f }
        box.addView(kakaoStatus)
        val hashText = TextView(this).apply {
            setTextIsSelectable(true)
            text = "키 해시: " + runCatching { KakaoMemo.keyHash(this@MainActivity) }.getOrDefault("(읽을 수 없음)")
        }
        box.addView(hashText)
        addButton("키 해시 복사 (카카오 개발자 사이트 Android 플랫폼에 등록)") {
            val hash = runCatching { KakaoMemo.keyHash(this) }.getOrNull()
            if (hash != null) {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("키 해시", hash))
                toast("복사했어요")
            }
        }
        addButton("카카오 로그인 (메시지 전송 허용)") {
            KakaoMemo.login(this) { _, message -> toast(message); refreshKakao() }
        }
        kakaoSwitch = CheckBox(this).apply {
            text = "말로 한 메모를 카톡 '나와의 채팅'으로도 보내기"
            isChecked = KakaoMemo.isOn(this@MainActivity)
            setOnCheckedChangeListener { _, on -> KakaoMemo.setOn(this@MainActivity, on) }
        }
        box.addView(kakaoSwitch)
        addButton("시험으로 한 번 보내기") {
            KakaoMemo.send("헤이 자비스 연결 시험 메시지예요") { ok ->
                toast(if (ok) "보냈어요. 카톡 '나와의 채팅'을 확인해 보세요" else "보내지 못했어요. 로그인과 동의항목을 확인해 주세요")
            }
        }
        addButton("카카오 로그아웃") { KakaoMemo.logout { refreshKakao() } }

        // ── 명령 연습 (글자로 확인) ──
        addTitle("명령 확인해 보기")
        val testInput = EditText(this).apply { hint = "예: 일정 내일 오후 3시 치과" }
        box.addView(testInput)
        val testResult = TextView(this)
        addButton("어떻게 처리되는지 보기 (실제로 넣지는 않음)") {
            // 결과가 보이도록 키보드를 내린다
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(testInput.windowToken, 0)
            val text = testInput.text.toString()
            val now = LocalDateTime.now()
            testResult.text = when (val a = VoiceActions.parse(text, now)) {
                is VoiceAction.AddMemo -> "→ 메모: ${a.text}"
                is VoiceAction.AddEvent ->
                    "→ 일정: ${VoiceActions.describe(a.date, a.time, now.toLocalDate())}" +
                        (if (a.allDay) " (하루 종일)" else "") + " · ${a.title}"
                null -> {
                    val cmd = CommandStore.match(this, listOf(text))
                    if (cmd == null) "맞는 명령이 없어요" else "→ ${appName(cmd.pkg)} 열기" +
                        if (cmd.clickVoice) " + 음성 모드" else ""
                }
            }
        }
        box.addView(testResult)

        // 키보드가 올라오면 화면이 줄어들고(테마 + adjustResize), 입력칸이 보이도록 스크롤된다
        val scroll = ScrollView(this).apply { addView(box) }
        // 입력칸을 누르면 키보드가 올라온 뒤 결과 글자까지 보이게 스크롤
        val showTestArea = { scroll.postDelayed({ scroll.smoothScrollTo(0, testResult.bottom + 48) }, 350) }
        testInput.setOnFocusChangeListener { _, focused -> if (focused) showTestArea() }
        testInput.setOnClickListener { showTestArea() }
        setContentView(scroll)
        refreshList()
    }

    override fun onResume() {
        super.onResume()
        handler.post(statusUpdater)
        refreshMemos()
        calButton?.text = calendarLabel()   // 권한을 막 허용했을 수도 있으니 다시 읽음
        refreshKakao()
    }

    private fun calendarLabel(): String {
        if (!CalendarWriter.hasPermission(this)) return "일정 넣을 캘린더 고르기 (먼저 1번에서 권한 허용)"
        val c = CalendarWriter.chosen(this) ?: return "일정 넣을 캘린더: 없음"
        return "일정 넣을 캘린더: ${c.name}" + if (c.account.isNotEmpty() && c.account != c.name) " (${c.account})" else ""
    }

    private fun showCalendarPicker(onPicked: (String) -> Unit) {
        val cals = CalendarWriter.list(this)
        if (cals.isEmpty()) {
            toast(if (CalendarWriter.hasPermission(this)) "쓸 수 있는 캘린더가 없어요" else "먼저 캘린더 권한을 허용해 주세요")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("일정 넣을 캘린더")
            .setItems(cals.map { "${it.name}  ${it.account}" }.toTypedArray()) { _, which ->
                CalendarWriter.choose(this, cals[which].id)
                onPicked(calendarLabel())
            }
            .show()
    }

    // 저장된 메모를 "내용 [공유] [삭제]" 줄로 보여줌 (최신이 위)
    private fun refreshMemos() {
        memoBox.removeAllViews()
        val list = MemoStore.load(this)
        if (list.isEmpty()) {
            memoBox.addView(TextView(this).apply { text = "아직 메모가 없어요." })
            return
        }
        val fmt = DateTimeFormatter.ofPattern("M/d HH:mm")
        list.forEachIndexed { i, m ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val label = TextView(this).apply {
                val t = Instant.ofEpochMilli(m.time).atZone(ZoneId.systemDefault()).format(fmt)
                text = "${m.text}\n$t"
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val share = Button(this).apply {
                text = "공유"
                setOnClickListener {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, m.text)
                    startActivity(Intent.createChooser(send, "메모 보내기"))
                }
            }
            val delete = Button(this).apply {
                text = "삭제"
                setOnClickListener {
                    MemoStore.save(this@MainActivity, list.filterIndexed { j, _ -> j != i })
                    refreshMemos()
                }
            }
            row.addView(label); row.addView(share); row.addView(delete)
            memoBox.addView(row)
        }
    }

    override fun onPause() {
        handler.removeCallbacks(statusUpdater)
        super.onPause()
    }

    // 0.3초마다 상태와 최근 호출어 점수를 갱신
    private val statusUpdater = object : Runnable {
        override fun run() {
            val service = if (WakeService.instance != null) "대기 중" else "꺼짐"
            val a11y = if (JarvisAccessibility.instance != null) "켜짐" else "꺼짐 (2번 버튼)"
            val wakeName = if (WakeService.customWakeOn) "직접 정한 호출어: ${WakeService.wakeWords.joinToString(", ")}" else "Hey Jarvis (기본)"
            statusText.text = "호출어 대기: $service\n지금 호출어: $wakeName\n운전 자동: ${WakeService.driveStatus()}\n접근성 서비스: $a11y\n" +
                (if (WakeService.selfTestScore >= 0f)
                    "자체 시험 점수: %.3f (%s)\n".format(WakeService.selfTestScore,
                        if (WakeService.selfTestScore >= 0.5f) "계산 정상" else "계산 이상") else "") +
                "마이크 소리: %.1f%% (값 ${WakeService.micLevel} / 32767, 말하면 수백~수천으로 올라가야 정상)\n".format(WakeService.micLevel * 100f / 32767) +
                "최근 2초 최고 점수: %.2f  (\"헤이 자비스\"라고 하면 올라가요)".format(WakeService.recentBest) +
                (if (WakeService.lastAction.isNotEmpty()) "\n마지막으로 넣은 것: ${WakeService.lastAction}" else "")
            if (WakeService.lastAction != shownAction) { shownAction = WakeService.lastAction; refreshMemos() }
            handler.postDelayed(this, 300)
        }
    }

    private fun addButton(label: String, onClick: () -> Unit): Button {
        val b = Button(this).apply {
            text = label
            setAllCaps(false)
            setOnClickListener { onClick() }
        }
        box.addView(b)
        return b
    }

    private fun addTitle(label: String) {
        box.addView(TextView(this).apply { text = label; textSize = 20f; setPadding(0, 56, 0, 16) })
    }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        "$pkg (설치 안 됨)"
    }

    // 저장된 명령어를 "단어 → 앱 이름 [삭제]" 줄로 보여줌
    private fun refreshList() {
        listBox.removeAllViews()
        val list = CommandStore.load(this)
        list.forEachIndexed { i, c ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val label = TextView(this).apply {
                text = "${c.words.joinToString(", ")} → ${appName(c.pkg)}" + if (c.clickVoice) " (음성 모드)" else ""
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val delete = Button(this).apply {
                text = "삭제"
                setOnClickListener {
                    CommandStore.save(this@MainActivity, list.filterIndexed { j, _ -> j != i })
                    refreshList()
                }
            }
            row.addView(label)
            row.addView(delete)
            listBox.addView(row)
        }
    }

    // 폰에 설치된 앱 목록에서 하나 고르기
    private fun showAppPicker(onPick: (String, String) -> Unit) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .sortedBy { it.second }
        AlertDialog.Builder(this)
            .setTitle("열 앱 선택")
            .setItems(apps.map { it.second }.toTypedArray()) { _, which ->
                onPick(apps[which].first, apps[which].second)
            }
            .show()
    }

    private fun refreshKakao() {
        kakaoStatus.text = when {
            !KakaoMemo.isConfigured -> "꺼짐: gradle.properties 에 카카오 네이티브 앱 키를 넣고 다시 빌드해 주세요."
            KakaoMemo.isLoggedIn() -> "연결됨: 말로 한 메모가 카톡으로도 가요."
            else -> "연결 안 됨: 아래 '카카오 로그인'을 눌러 주세요."
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
