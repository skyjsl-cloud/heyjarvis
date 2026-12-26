package com.example.heyjarvis

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * openWakeWord 처리 과정(소리 → 멜 스펙트로그램 → 음성 임베딩 → 호출어 점수)을 그대로 옮긴 클래스.
 * 16kHz 소리를 1280샘플(80ms)씩 process()에 넣으면 0~1 사이 "헤이 자비스" 점수를 돌려준다.
 * 같은 계산을 파이썬 공식 라이브러리와 비교해 점수가 일치하는 것을 확인했다.
 */
class WakeWordEngine(context: Context, wakeModelFile: String) {
    private val env = OrtEnvironment.getEnvironment()
    private val melSession: OrtSession
    private val embSession: OrtSession
    private val wakeSession: OrtSession
    private val wakeInputName: String

    private val raw = ArrayDeque<Short>()        // 최근 소리 샘플
    private val mel = ArrayDeque<FloatArray>()   // 멜 스펙트로그램 프레임 (32칸씩)
    private val feat = ArrayDeque<FloatArray>()  // 음성 임베딩 (96칸씩)
    private var featureCount = 0

    init {
        fun load(name: String) =
            env.createSession(context.assets.open(name).use { it.readBytes() }, OrtSession.SessionOptions())
        melSession = load("melspectrogram.onnx")
        embSession = load("embedding_model.onnx")
        wakeSession = load(wakeModelFile)
        wakeInputName = wakeSession.inputNames.first()
        reset()
    }

    fun reset() {
        raw.clear(); mel.clear(); feat.clear(); featureCount = 0
        repeat(76) { mel.addLast(FloatArray(32) { 1f }) }   // 원본 라이브러리와 같은 초기값
    }

    fun process(chunk: ShortArray): Float {
        // 1) 최근 1280+480 샘플만 유지 (원본과 같은 방식)
        chunk.forEach { raw.addLast(it) }
        while (raw.size > CHUNK + 480) raw.removeFirst()

        // 2) 멜 스펙트로그램 계산 → 값/10+2 변환
        val audio = FloatArray(raw.size) { raw[it].toFloat() }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(audio), longArrayOf(1, audio.size.toLong())).use { input ->
            melSession.run(mapOf("input" to input)).use { out ->
                val values = (out[0] as OnnxTensor).floatBuffer
                repeat(values.remaining() / 32) {
                    val row = FloatArray(32)
                    values.get(row)
                    for (i in 0 until 32) row[i] = row[i] / 10f + 2f
                    mel.addLast(row)
                }
            }
        }
        while (mel.size > 120) mel.removeFirst()

        // 3) 최근 76프레임 → 임베딩 1개
        val window = FloatArray(76 * 32)
        val start = mel.size - 76
        for (f in 0 until 76) System.arraycopy(mel[start + f], 0, window, f * 32, 32)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(window), longArrayOf(1, 76, 32, 1)).use { input ->
            embSession.run(mapOf("input_1" to input)).use { out ->
                val e = FloatArray(96)
                (out[0] as OnnxTensor).floatBuffer.get(e)
                feat.addLast(e)
            }
        }
        while (feat.size > 16) feat.removeFirst()
        featureCount++

        // 4) 최근 16개 임베딩(약 1.3초) → 호출어 점수
        if (featureCount < 16) return 0f
        val x = FloatArray(16 * 96)
        feat.forEachIndexed { i, e -> System.arraycopy(e, 0, x, i * 96, 96) }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, 16, 96)).use { input ->
            wakeSession.run(mapOf(wakeInputName to input)).use { out ->
                return (out[0] as OnnxTensor).floatBuffer.get(0)
            }
        }
    }

    fun close() {
        melSession.close(); embSession.close(); wakeSession.close()
    }

    companion object {
        const val CHUNK = 1280   // 80ms @ 16kHz
    }
}
