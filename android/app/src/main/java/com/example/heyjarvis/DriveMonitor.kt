package com.example.heyjarvis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * GPS 속도로 "차로 달리는 중"인지 판단한다.
 * - 정해 둔 속도 이상이 두 번 연달아 나오면 → 운전 시작
 * - 시속 5km 넘게 움직인 적이 정해 둔 시간(기본 5분) 동안 없으면 → 운전 끝
 *   (지하주차장처럼 GPS가 안 잡혀도 시간이 지나면 끝난 것으로 본다)
 */
class DriveMonitor(
    private val ctx: Context,
    private val onDrivingChanged: (Boolean) -> Unit,
) {
    private val lm = ctx.getSystemService(LocationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var intervalMs = 0L
    private var prev: Location? = null
    private var fastCount = 0
    private var lastMoveAt = 0L

    var driving = false
        private set
    val active get() = running

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    /** 멈춤 시간을 주기적으로 확인 (GPS가 안 잡혀 위치가 안 들어와도 끝낼 수 있게) */
    private val stopChecker = object : Runnable {
        override fun run() {
            if (!running) return
            if (driving && SystemClock.elapsedRealtime() - lastMoveAt > stopAfterMs()) setDriving(false)
            handler.postDelayed(this, 30_000L)
        }
    }

    fun start() {
        if (running) return
        if (!hasPermission(ctx)) { Log.w(WakeService.TAG, "위치 권한이 없어 운전 감지를 못 해요"); return }
        running = true
        prev = null
        fastCount = 0
        request(IDLE_INTERVAL)
        handler.postDelayed(stopChecker, 30_000L)
        Log.i(WakeService.TAG, "운전 감지 시작 (${startKmh}km/h 이상, ${stopMinutes}분 멈추면 끝)")
    }

    fun stop() {
        running = false
        handler.removeCallbacks(stopChecker)
        try { lm.removeUpdates(listener) } catch (_: Exception) {}
        intervalMs = 0L
        if (driving) { driving = false; lastKmh = 0f }
    }

    /** 위치 받는 간격 바꾸기: 속도 확인 중엔 10초, 운전 중엔 5초 */
    private fun request(ms: Long) {
        if (intervalMs == ms) return
        try {
            lm.removeUpdates(listener)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, ms, 0f, listener, Looper.getMainLooper())
            intervalMs = ms
        } catch (e: SecurityException) {
            Log.e(WakeService.TAG, "위치 권한이 없어요", e)
        } catch (e: Exception) {
            Log.e(WakeService.TAG, "GPS를 켤 수 없어요", e)
        }
    }

    private fun onFix(loc: Location) {
        val kmh = speedKmh(loc)
        prev = loc
        if (kmh == null) return
        lastKmh = kmh
        val now = SystemClock.elapsedRealtime()
        if (kmh >= MOVING_KMH) lastMoveAt = now
        if (!driving) {
            fastCount = if (kmh >= startKmh) fastCount + 1 else 0
            if (fastCount >= 2) { lastMoveAt = now; setDriving(true) }
        } else if (now - lastMoveAt > stopAfterMs()) {
            setDriving(false)
        }
    }

    /** GPS가 준 속도를 쓰고, 없으면 앞 위치와의 거리·시간으로 계산 (부정확한 위치는 버림) */
    private fun speedKmh(loc: Location): Float? {
        if (loc.hasSpeed()) return loc.speed * 3.6f
        val p = prev ?: return null
        if (loc.accuracy > 50f || p.accuracy > 50f) return null
        val sec = (loc.elapsedRealtimeNanos - p.elapsedRealtimeNanos) / 1e9f
        if (sec < 1f || sec > 120f) return null
        return p.distanceTo(loc) / sec * 3.6f
    }

    private fun setDriving(on: Boolean) {
        if (driving == on) return
        driving = on
        fastCount = 0
        if (!on) lastKmh = 0f
        Log.i(WakeService.TAG, if (on) "운전 시작 감지" else "운전 끝 (${stopMinutes}분 멈춤)")
        request(if (on) DRIVE_INTERVAL else IDLE_INTERVAL)
        onDrivingChanged(on)
    }

    private fun stopAfterMs() = stopMinutes * 60_000L

    companion object {
        const val IDLE_INTERVAL = 10_000L
        const val DRIVE_INTERVAL = 5_000L
        const val MOVING_KMH = 5f        // 이보다 느리면 "멈춤"으로 본다
        const val DEFAULT_START_KMH = 20
        const val DEFAULT_STOP_MINUTES = 5

        @Volatile var enabled = false
        @Volatile var startKmh = DEFAULT_START_KMH
        @Volatile var stopMinutes = DEFAULT_STOP_MINUTES
        @Volatile var lastKmh = 0f       // 설정 화면에 보여줄 최근 속도

        fun load(ctx: Context) {
            val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
            enabled = p.getBoolean("driveAuto", false)
            startKmh = p.getInt("driveStartKmh", DEFAULT_START_KMH)
            stopMinutes = p.getInt("driveStopMin", DEFAULT_STOP_MINUTES)
        }

        fun save(ctx: Context, on: Boolean, kmh: Int, minutes: Int) {
            ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putBoolean("driveAuto", on).putInt("driveStartKmh", kmh).putInt("driveStopMin", minutes).apply()
            enabled = on
            startKmh = kmh
            stopMinutes = minutes
        }

        fun hasPermission(ctx: Context) =
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }
}
