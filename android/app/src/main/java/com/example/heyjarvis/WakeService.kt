package com.example.heyjarvis

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.time.LocalDateTime
import java.util.Locale

/**
 * 알림을 띄운 채 계속 "헤이 자비스"를 듣는 서비스.
 * 호출어가 들리면 삑 → 뒤에 오는 한국어 명령을 받아 적고 → 맞는 앱을 연다.
 */
class WakeService : Service() {
    private var engine: WakeWordEngine? = null
    @Volatile private var listening = false
    private var audioThread: Thread? = null
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var cpuLock: PowerManager.WakeLock? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        // 화면이 꺼져도 CPU가 잠들지 않게 해서 계속 듣는다 (배터리를 조금 더 쓴다)
        cpuLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HeyJarvis:listen")
            .apply { setReferenceCounted(false); acquire() }
        loadWakeSettings(this)
        DriveMonitor.load(this)
        drive = DriveMonitor(this) { on -> onDrivingChanged(on) }
        showNotification(statusTitle())
        getSharedPreferences("settings", MODE_PRIVATE).let {
            micMode = it.getInt("micMode", MIC_DEFAULT)
            threshold = it.getFloat("threshold", threshold)
            loadWakeSettings(this)
        }
        initTts()
        try {
            engine = WakeWordEngine(this, "hey_jarvis_v0.1.onnx")
        } catch (e: Exception) {
            Log.e(TAG, "모델 불러오기 실패 (assets 폴더의 .onnx 파일 3개 확인)", e)
            showNotification("모델을 불러오지 못했어요")
        }
        setupDrive()
        startWake()
    }

    // ───────── 운전할 때만 듣기 ─────────
    // 평소: 마이크·GPS 끄고 CPU도 재움 → 활동 인식이 "차에 탐"을 알려 주면 GPS로 속도 확인
    // → 설정 속도를 넘으면 호출어 듣기 → 멈춘 채 정해 둔 시간이 지나면 끄고 다시 절전
    private var drive: DriveMonitor? = null
    private var arOk = false        // 활동 인식을 쓸 수 있는지 (못 쓰면 GPS로 계속 감지)
    private var inVehicle = false   // 활동 인식이 "차에 탔다"고 한 상태
    private val vehicleTimeout = Runnable {
        // 차에 탔다는데 30분 동안 운전으로 판단되지 않으면 GPS를 끄고 절전으로
        if (drive?.driving != true) { inVehicle = false; updateGps(); showNotification(statusTitle()) }
    }

    /** 운전 자동 모드가 켜져 있고 지금 운전 중이 아니면 마이크를 쓰지 않고 쉰다 */
    private fun resting() = DriveMonitor.enabled && DriveMonitor.hasPermission(this) && drive?.driving != true

    private fun statusTitle(): String {
        val name = if (customWakeOn) "\"${wakeWords.firstOrNull() ?: "호출어"}\"" else "헤이 자비스"
        return when {
            !resting() && !DriveMonitor.enabled -> "$name 대기 중"
            !resting() -> "운전 중 · $name 듣는 중"
            drive?.active == true && arOk -> "차 탑승 감지 · 속도 확인 중"
            drive?.active == true -> "운전 감지 대기 중 (GPS, ${DriveMonitor.startKmh}km/h 넘으면 켜짐)"
            else -> "절전 중 · 차에 타면 자동으로 켜져요"
        }
    }

    private fun setupDrive() {
        if (!DriveMonitor.enabled || !DriveMonitor.hasPermission(this)) {
            VehicleDetector.stop(this)
            arOk = false
            inVehicle = false
            handler.removeCallbacks(vehicleTimeout)
            drive?.stop()
            updateCpuLock()
            return
        }
        VehicleDetector.start(this) { ok ->
            arOk = ok
            if (!ok) Log.w(TAG, "활동 인식이 안 돼서 GPS로 계속 감지해요 (배터리를 더 써요)")
            updateGps()
            showNotification(statusTitle())
        }
        updateGps()
    }

    private fun gpsWanted() = DriveMonitor.enabled && (!arOk || inVehicle || drive?.driving == true)

    private fun updateGps() {
        if (gpsWanted()) drive?.start() else drive?.stop()
        updateCpuLock()
    }

    /** 듣는 중이거나 GPS를 쓰는 중에만 CPU를 깨워 두고, 절전 중엔 놓아준다 */
    private fun updateCpuLock() {
        val lock = cpuLock ?: return
        val need = !resting() || drive?.active == true
        if (need && !lock.isHeld) lock.acquire() else if (!need && lock.isHeld) lock.release()
    }

    /** 활동 인식이 차에 탐(true)/내림(false)을 알려 줌 */
    fun onVehicle(entered: Boolean) {
        if (!DriveMonitor.enabled) return
        handler.removeCallbacks(vehicleTimeout)
        inVehicle = entered
        if (entered && drive?.driving != true) handler.postDelayed(vehicleTimeout, 30 * 60_000L)
        updateGps()
        showNotification(statusTitle())
    }

    private fun onDrivingChanged(on: Boolean) {
        handler.removeCallbacks(vehicleTimeout)
        updateCpuLock()
        showNotification(statusTitle())
        if (on) {
            speakThenListen("운전 중이네요. 자비스 켤게요")   // 안내가 끝나면 듣기 시작
        } else {
            stopWake()
            recognizer?.cancel()
            beep(ToneGenerator.TONE_PROP_ACK, 200)
            // 아직 차 안이면(잠깐 정차) 속도 확인은 계속, 30분 지나도 출발 안 하면 절전
            if (inVehicle) handler.postDelayed(vehicleTimeout, 30 * 60_000L)
            updateGps()
            showNotification(statusTitle())
        }
    }

    /** 설정 화면에서 운전 자동 모드를 바꿨을 때 */
    private fun applyDrive() {
        setupDrive()
        showNotification(statusTitle())
        if (resting()) stopWake() else startWake()
        updateCpuLock()
    }

    private fun showNotification(text: String) {
        val channelId = "wake"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channelId, "호출어 대기", NotificationManager.IMPORTANCE_LOW)
        )
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (DriveMonitor.enabled && DriveMonitor.hasPermission(this) && android.os.Build.VERSION.SDK_INT >= 29)
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this, 1, notification, type
        )
    }

    /** 호출어 대기 시작: 설정에 따라 기본(Hey Jarvis 모델) 또는 직접 정한 호출어(한국어 받아쓰기) */
    fun startWake() {
        if (resting()) return   // 운전할 때만 듣기: 지금은 쉬는 중
        if (customWakeOn) startCustomWake() else startModelWake()
    }

    /** 기본 방식: 별도 스레드에서 마이크를 80ms씩 읽어 "Hey Jarvis" 점수를 계산한다. */
    @SuppressLint("MissingPermission")
    private fun startModelWake() {
        val eng = engine ?: return
        if (listening) return
        audioThread?.join(1000)   // 이전 녹음이 마이크를 완전히 놓을 때까지 대기
        eng.reset()
        listening = true
        audioThread = Thread {
            val chunkSize = WakeWordEngine.CHUNK
            val minBuf = AudioRecord.getMinBufferSize(
                16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            var rec: AudioRecord? = null
            val chunk = ShortArray(chunkSize)
            try {
                // 자체 시험: 미리 녹음해 둔 "Hey Jarvis"로 점수 계산이 정상인지 확인 (서비스 시작 후 한 번)
                if (selfTestScore < 0f) {
                    try {
                        val bytes = assets.open("selftest_hey_jarvis.pcm").use { it.readBytes() }
                        val samples = ShortArray(bytes.size / 2) { i ->
                            ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xff)).toShort()
                        }
                        eng.reset()
                        var best = 0f
                        var i = 0
                        while (i + chunkSize <= samples.size) {
                            best = maxOf(best, eng.process(samples.copyOfRange(i, i + chunkSize)))
                            i += chunkSize
                        }
                        eng.reset()
                        selfTestScore = best
                        Log.i(TAG, "자체 시험(녹음된 Hey Jarvis) 점수 %.3f → %s".format(best, if (best >= 0.5f) "계산 정상" else "계산 이상"))
                    } catch (t: Throwable) {
                        selfTestScore = 0f
                        Log.e(TAG, "자체 시험 실패", t)
                    }
                }

                val source = MIC_SOURCES.getOrElse(micMode) { MIC_SOURCES[0] }
                rec = AudioRecord(
                    source, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, chunkSize * 4)
                )
                Log.i(TAG, "마이크 상태: 준비=${rec.state == AudioRecord.STATE_INITIALIZED} (방식 ${MIC_NAMES[micMode]}, 버퍼 $minBuf)")
                rec.startRecording()
                Log.i(TAG, "호출어 대기 시작 (마이크 방식: ${MIC_NAMES[micMode]}, 녹음중=${rec.recordingState == AudioRecord.RECORDSTATE_RECORDING})")
                var chunks = 0
                var levelMax = 0
                var scoreMax = 0f
                var emptyReads = 0
                var firstRead = true
                var firstScore = true
                var engineFailed = false
                while (listening) {
                    var filled = 0
                    while (filled < chunkSize && listening) {
                        val n = rec.read(chunk, filled, chunkSize - filled)
                        if (n < 0) { Log.e(TAG, "마이크 읽기 실패: 코드 $n"); listening = false }
                        if (n <= 0) {
                            if (++emptyReads % 200 == 1) Log.w(TAG, "마이크에서 데이터가 안 와요 (빈 읽기 ${emptyReads}번)")
                            Thread.sleep(10)
                            break
                        }
                        filled += n
                    }
                    if (filled < chunkSize) continue
                    if (firstRead) { firstRead = false; Log.i(TAG, "첫 소리 데이터 받음") }
                    // 최근 5초 마이크 소리를 보관 (설정 화면에서 파일로 저장해 확인용)
                    synchronized(recentAudio) {
                        for (s in chunk) { recentAudio[recentPos] = s; recentPos = (recentPos + 1) % recentAudio.size }
                    }

                    // 소리 크기는 점수 계산보다 먼저 잰다 (계산이 막혀도 화면에 보이게)
                    var peak = 0
                    for (s in chunk) { val a = if (s < 0) -s.toInt() else s.toInt(); if (a > peak) peak = a }
                    levelMax = maxOf(levelMax, peak)
                    micLevel = maxOf(peak, (micLevel * 0.8f).toInt())

                    val score = if (engineFailed) 0f else try {
                        val t0 = System.currentTimeMillis()
                        val s = eng.process(chunk)
                        if (firstScore) { firstScore = false; Log.i(TAG, "첫 점수 계산 완료 (${System.currentTimeMillis() - t0}ms)") }
                        s
                    } catch (t: Throwable) {
                        engineFailed = true
                        Log.e(TAG, "점수 계산 실패 (ONNX 버전 문제일 수 있음)", t)
                        0f
                    }
                    lastScore = score
                    scoreMax = maxOf(scoreMax, score)
                    if (++chunks % 25 == 0) {   // 2초마다
                        recentBest = scoreMax
                        Log.i(TAG, "2초 요약: 소리 최대 $levelMax (32767 만점, %.1f%%), 최고 점수 %.3f".format(levelMax * 100f / 32767, scoreMax))
                        levelMax = 0; scoreMax = 0f
                    }
                    if (score >= threshold) {
                        Log.i(TAG, "헤이 자비스 감지 (점수 $score)")
                        listening = false
                        handler.post { onWakeWord() }
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "녹음 오류", e)
                listening = false
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                rec?.release()   // 마이크 반납
            }
        }.also { it.start() }
    }

    fun stopWake() {
        listening = false
        audioThread?.join(1000)
        audioThread = null
        stopCustomWake()
    }

    // ───────── 직접 정한 호출어 (한국어 받아쓰기로 계속 듣기) ─────────
    private var wakeRecognizer: SpeechRecognizer? = null
    @Volatile private var customListening = false
    private var wakeGen = 0   // 다시 시작할 때마다 바뀜: 예전에 예약된 재시작이 겹쳐 돌지 않게

    /** 휴대폰의 한국어 음성 인식으로 계속 받아 적다가, 정한 호출어가 들리면 반응한다 */
    private fun startCustomWake() {
        if (customListening) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Log.e(TAG, "이 폰에서 음성 인식을 쓸 수 없어 기본 방식으로 들어요")
            startModelWake()
            return
        }
        customListening = true
        wakeGen++
        lastScore = 0f
        Log.i(TAG, "직접 정한 호출어 대기 시작: ${wakeWords.joinToString(", ")}")
        listenForWakeWord()
    }

    private fun stopCustomWake() {
        customListening = false
        wakeGen++
        try { wakeRecognizer?.cancel() } catch (_: Exception) {}
        wakeRecognizer?.destroy()
        wakeRecognizer = null
    }

    private fun listenForWakeWord() {
        if (!customListening) return
        val gen = wakeGen
        val again = { delay: Long -> handler.postDelayed({ if (gen == wakeGen) listenForWakeWord() }, delay) }
        wakeRecognizer?.destroy()
        wakeRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        var handled = false
        fun check(texts: List<String>, isFinal: Boolean) {
            if (handled || !customListening) return
            val after = findWakeWord(texts)
            if (after != null) {
                handled = true
                Log.i(TAG, "호출어 감지: $texts")
                lastScore = 1f
                customListening = false
                val rest = after
                // 받아쓰기를 끝까지 마친 뒤 다음 단계로 (마이크를 넘겨주기 위해)
                val done = wakeRecognizer
                wakeRecognizer = null
                handler.post { try { done?.cancel() } catch (_: Exception) {}; done?.destroy() }
                if (rest.length >= 2 && isFinal) {
                    // "자비스 카카오톡 열어줘"처럼 한 번에 말한 경우 바로 실행
                    runCommand(listOf(rest))
                } else {
                    beep(ToneGenerator.TONE_PROP_BEEP, 150)
                    handler.postDelayed({ listenCommand() }, 350)
                }
            } else if (isFinal) {
                handled = true
                again(250L)   // 못 들었으면 바로 다시 듣기
            }
        }
        wakeRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                check(results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf(), true)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val texts = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
                // 호출어만 말하고 멈춘 경우를 빨리 잡는다 (뒤에 말이 더 이어지면 최종 결과에서 처리)
                val after = findWakeWord(texts) ?: return
                if (after.isEmpty()) check(texts, false)
            }
            override fun onError(error: Int) {
                if (handled) return
                handled = true
                // 7(못 알아들음)·6(조용함)은 평소 상황: 잠깐 쉬고 다시 듣는다
                if (error != 7 && error != 6) Log.w(TAG, "호출어 받아쓰기 오류: 코드 $error")
                again(if (error == 7 || error == 6) 250L else 1500L)
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                micLevel = maxOf(0, ((rmsdB + 2f) * 2000f).toInt()).coerceAtMost(32767)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        try {
            wakeRecognizer?.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "호출어 받아쓰기 시작 실패", e)
            again(2000L)
        }
    }

    private fun beep(tone: Int, ms: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
            tg.startTone(tone, ms)
            handler.postDelayed({ tg.release() }, ms + 200L)
        } catch (e: RuntimeException) {
            Log.w(TAG, "소리 재생 실패", e)
        }
    }

    private fun onWakeWord() {
        stopWake()   // 마이크를 음성 인식에 넘겨줌
        beep(ToneGenerator.TONE_PROP_BEEP, 150)
        handler.postDelayed({ listenCommand() }, 350)   // 삑 소리가 명령에 섞이지 않게 잠깐 대기
    }

    /** "헤이 자비스" 뒤에 오는 명령을 한국어로 받아 적기 */
    private fun listenCommand() {
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                val texts = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                Log.i(TAG, "명령 인식: $texts")
                runCommand(texts)
            }
            override fun onError(error: Int) {
                Log.w(TAG, "명령 인식 실패: 코드 $error")
                beep(ToneGenerator.TONE_PROP_NACK, 300)
                startWake()
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        recognizer?.startListening(intent)
    }

    private fun runCommand(texts: List<String>) {
        // 1) 메모·일정 추가는 화면을 켜지 않고 바로 처리하고 말로 알려 준다
        val heard = texts.firstOrNull().orEmpty()
        val now = LocalDateTime.now()
        when (val action = VoiceActions.parse(heard, now)) {
            is VoiceAction.AddMemo -> {
                MemoStore.add(this, action.text)
                lastAction = "메모: ${action.text}"
                if (KakaoMemo.isOn(this) && KakaoMemo.isLoggedIn()) {
                    // 카톡 나에게 보내기 결과를 듣고 나서 한 번에 알려 준다 (응답이 늦으면 8초 뒤 먼저 알림)
                    var spoken = false
                    val fallback = Runnable { if (!spoken) { spoken = true; speakThenListen("메모했어요. 카톡 전송은 확인하지 못했어요") } }
                    handler.postDelayed(fallback, 8_000)
                    KakaoMemo.send(action.text) { ok ->
                        handler.post {
                            if (spoken) return@post
                            spoken = true
                            handler.removeCallbacks(fallback)
                            speakThenListen(
                                if (ok) "메모해서 카톡으로 보냈어요. ${action.text}"
                                else "메모는 저장했는데 카톡 전송은 실패했어요"
                            )
                        }
                    }
                } else {
                    speakThenListen("메모했어요. ${action.text}")
                }
                return
            }
            is VoiceAction.AddEvent -> {
                val whenText = VoiceActions.describe(action.date, action.time, now.toLocalDate())
                val msg = when (CalendarWriter.insert(this, action)) {
                    CalendarWriter.Result.OK -> "$whenText, ${action.title} 일정을 넣었어요"
                    CalendarWriter.Result.NO_PERMISSION -> "캘린더 권한이 없어요. 헤이 자비스 앱에서 권한을 허용해 주세요"
                    CalendarWriter.Result.NO_CALENDAR -> "일정을 넣을 캘린더를 찾지 못했어요"
                    CalendarWriter.Result.FAILED -> "일정을 넣지 못했어요"
                }
                lastAction = "일정: $whenText ${action.title}"
                speakThenListen(msg)
                return
            }
            null -> {}
        }

        // 2) 앱 열기
        val cmd = CommandStore.match(this, texts)
        val a11y = JarvisAccessibility.instance
        if (cmd == null || a11y == null) {
            Log.w(TAG, if (cmd == null) "맞는 명령 없음" else "접근성 서비스가 꺼져 있음")
            beep(ToneGenerator.TONE_PROP_NACK, 300)
            startWake()
            return
        }
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val screenOff = !getSystemService(PowerManager::class.java).isInteractive
        if (locked || screenOff) {
            Log.i(TAG, "화면 꺼짐/잠김 → 잠금 해제 후 열기")
            a11y.openViaUnlock(cmd.pkg, cmd.clickVoice)
        } else {
            a11y.openApp(cmd.pkg, cmd.clickVoice)
        }

        // 안전장치: 잠시 뒤에도 연 앱이 화면에 없으면 다시 대기 (잠금 해제할 시간을 30초 준다)
        handler.postDelayed({
            if (JarvisAccessibility.instance?.openedAppInFront != true) startWake()
        }, if (locked || screenOff) 30_000L else 15_000L)
    }

    /** 결과를 한국어로 말해 주고, 말이 끝나면 다시 호출어를 듣는다 (자기 목소리에 반응하지 않게) */
    private fun speakThenListen(text: String) {
        val t = tts
        Log.i(TAG, "안내: $text")
        if (t == null || !ttsReady) {
            beep(ToneGenerator.TONE_PROP_ACK, 200)
            handler.postDelayed({ startWake() }, 400)
            return
        }
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis")
    }

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS &&
                (tts?.setLanguage(Locale.KOREAN) ?: TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE
            if (!ttsReady) Log.w(TAG, "한국어 음성 안내를 쓸 수 없어 소리로만 알려요")
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { handler.post { startWake() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { handler.post { startWake() } }
        })
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tts?.shutdown()
        recognizer?.destroy()
        stopWake()
        drive?.stop()
        VehicleDetector.stop(this)
        engine?.close()
        if (cpuLock?.isHeld == true) cpuLock?.release()
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val TAG = "HeyJarvis"
        @Volatile var threshold = 0.5f   // 0~1. 잘 못 알아들으면 낮추고, 엉뚱하게 켜지면 높인다
        @Volatile var lastScore = 0f      // 설정 화면에 보여줄 최근 점수
        @Volatile var recentBest = 0f     // 최근 2초 최고 점수
        @Volatile var micLevel = 0        // 마이크 소리 크기 (0~32767)
        const val MIC_DEFAULT = 2          // 이 갤럭시에서는 "일반 마이크"만 소리가 들어와서 기본값으로
        @Volatile var micMode = MIC_DEFAULT // 마이크 방식 (MIC_NAMES 순서)
        @Volatile var selfTestScore = -1f // 자체 시험 점수 (-1: 아직 안 함)
        val recentAudio = ShortArray(16000 * 5)   // 최근 5초 마이크 소리 (원형 버퍼)
        var recentPos = 0

        /** 최근 5초 마이크 소리를 16kHz 모노 WAV 바이트로 만든다 (오래된 것부터) */
        fun recentAudioWav(): ByteArray {
            val pcm = synchronized(recentAudio) {
                ShortArray(recentAudio.size) { i -> recentAudio[(recentPos + i) % recentAudio.size] }
            }
            val dataLen = pcm.size * 2
            val out = java.io.ByteArrayOutputStream(44 + dataLen)
            fun i32(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff); out.write(v shr 16 and 0xff); out.write(v shr 24 and 0xff) }
            fun i16(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff) }
            out.write("RIFF".toByteArray()); i32(36 + dataLen); out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(16000); i32(32000); i16(2); i16(16)
            out.write("data".toByteArray()); i32(dataLen)
            for (s in pcm) i16(s.toInt())
            return out.toByteArray()
        }
        val MIC_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )
        val MIC_NAMES = arrayOf("음성 인식용", "통화용(잡음 제거·자동 음량)", "일반 마이크(기본)")

        /** 마이크 방식을 바꾸고, 듣는 중이면 바로 다시 연다 */
        // 직접 정한 호출어 설정
        @Volatile var customWakeOn = false
        @Volatile var wakeWords: List<String> = listOf("자비스")
        const val DEFAULT_CUSTOM_WAKE = "자비스, 헤이 자비스"

        fun loadWakeSettings(ctx: android.content.Context) {
            val p = ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
            customWakeOn = p.getBoolean("customWakeOn", false)
            wakeWords = parseWakeWords(p.getString("customWake", DEFAULT_CUSTOM_WAKE) ?: DEFAULT_CUSTOM_WAKE)
        }

        fun parseWakeWords(text: String): List<String> =
            text.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
                .sortedByDescending { it.length }   // "헤이 자비스"를 "자비스"보다 먼저 찾는다

        private fun norm(s: String) = s.lowercase().replace(Regex("[\\s.,!?~·]"), "")

        /**
         * 받아 적은 문장들에서 호출어를 찾는다. 찾으면 호출어 뒤에 이어진 말(없으면 "")을, 못 찾으면 null.
         * 예) 호출어 "자비스", 문장 "자비스 카카오톡 열어줘" → "카카오톡 열어줘"
         */
        fun findWakeWord(texts: List<String>): String? {
            for (t in texts) {
                val compact = norm(t)
                for (w in wakeWords) {
                    val nw = norm(w)
                    if (nw.isEmpty()) continue
                    val i = compact.indexOf(nw)
                    if (i < 0) continue
                    // 원래 문장에서 호출어 뒤 부분을 띄어쓰기를 살려 잘라낸다
                    var seen = 0
                    var cut = t.length
                    for ((k, ch) in t.withIndex()) {
                        if (norm(ch.toString()).isEmpty()) continue
                        seen++
                        if (seen == i + nw.length) { cut = k + 1; break }
                    }
                    var rest = t.substring(cut).trim().trimStart(',', '.', '!', '?').trim()
                    // "자비스야", "자비스아" 처럼 부르는 말에 붙은 '야/아'는 뺀다 ("아빠"의 '아'는 그대로)
                    if (rest == "야" || rest == "아") rest = ""
                    else if (rest.startsWith("야 ") || rest.startsWith("아 ")) rest = rest.substring(2).trim()
                    return rest
                }
            }
            return null
        }

        /** 설정 화면에서 바꾼 호출어 방식·단어를 저장하고, 듣는 중이면 바로 새 방식으로 다시 시작 */
        fun applyWakeSettings(ctx: android.content.Context, on: Boolean, words: String) {
            ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit()
                .putBoolean("customWakeOn", on).putString("customWake", words).apply()
            customWakeOn = on
            wakeWords = parseWakeWords(words)
            instance?.let { s ->
                s.handler.post {
                    s.stopWake(); s.startWake()
                    s.showNotification(s.statusTitle())
                }
            }
        }

        /** 운전 자동 모드 저장하고, 서비스가 돌고 있으면 바로 반영 */
        fun applyDriveSettings(ctx: android.content.Context, on: Boolean, kmh: Int, minutes: Int) {
            DriveMonitor.save(ctx, on, kmh, minutes)
            instance?.let { s -> s.handler.post { s.applyDrive() } }
        }

        /** 설정 화면 상태 줄에 쓸 운전 상태 */
        fun driveStatus(): String {
            val s = instance
            return when {
                !DriveMonitor.enabled -> "꺼짐"
                s == null -> "켜짐 (3번 버튼으로 대기를 시작해야 동작)"
                s.drive?.driving == true -> "운전 중 (%.0f km/h) · 듣는 중".format(DriveMonitor.lastKmh)
                s.drive?.active == true -> (if (s.arOk) "차 탑승 감지 · " else "GPS로 감지 중 · ") +
                    "%.0f km/h (${DriveMonitor.startKmh}km/h 넘으면 켜짐)".format(DriveMonitor.lastKmh)
                else -> "절전 중 (차에 타면 감지)"
            }
        }

        /** 시험용: 차에 탄 것처럼 GPS 속도 확인을 시작 */
        fun simulateVehicle() {
            instance?.let { s -> s.handler.post { s.onVehicle(true) } }
        }

        fun changeMicMode(mode: Int) {
            micMode = mode
            instance?.let { s -> s.handler.post { s.stopWake(); s.startWake() } }
        }
        @Volatile var lastAction = ""     // 설정 화면에 보여줄 마지막 메모·일정
        var instance: WakeService? = null
    }
}
