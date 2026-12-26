package com.example.heyjarvis

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * 휴대폰의 "활동 인식"(동작 센서 기반, 저전력)으로 차에 탔는지/내렸는지만 알려 준다.
 * 실제 속도 확인은 탄 뒤에만 GPS로 한다.
 */
object VehicleDetector {
    private const val ACTION = "com.example.heyjarvis.VEHICLE"

    fun hasPermission(ctx: Context) = Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) ==
        PackageManager.PERMISSION_GRANTED

    private fun pending(ctx: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val intent = Intent(ctx, VehicleReceiver::class.java).setAction(ACTION)
        return PendingIntent.getBroadcast(ctx, 7, intent, flags)
    }

    /** 차 탑승/하차 알림 받기 시작. 성공 여부를 onResult로 알려 준다 (실패하면 GPS로만 감지) */
    @SuppressLint("MissingPermission")
    fun start(ctx: Context, onResult: (Boolean) -> Unit) {
        if (!hasPermission(ctx)) { onResult(false); return }
        val transitions = listOf(
            ActivityTransition.Builder().setActivityType(DetectedActivity.IN_VEHICLE)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build(),
            ActivityTransition.Builder().setActivityType(DetectedActivity.IN_VEHICLE)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build(),
        )
        try {
            ActivityRecognition.getClient(ctx)
                .requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), pending(ctx))
                .addOnSuccessListener { Log.i(WakeService.TAG, "활동 인식 시작 (차 탑승 감지)"); onResult(true) }
                .addOnFailureListener { e -> Log.e(WakeService.TAG, "활동 인식을 쓸 수 없어요", e); onResult(false) }
        } catch (e: Exception) {
            Log.e(WakeService.TAG, "활동 인식 시작 실패", e)
            onResult(false)
        }
    }

    @SuppressLint("MissingPermission")
    fun stop(ctx: Context) {
        try { ActivityRecognition.getClient(ctx).removeActivityTransitionUpdates(pending(ctx)) } catch (_: Exception) {}
    }
}

/** 활동 인식이 보내는 "차에 탐/내림" 소식을 서비스에 전달 */
class VehicleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        val last = result.transitionEvents.lastOrNull { it.activityType == DetectedActivity.IN_VEHICLE } ?: return
        val entered = last.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
        Log.i(WakeService.TAG, if (entered) "활동 인식: 차에 탄 것 같아요" else "활동 인식: 차에서 내린 것 같아요")
        WakeService.instance?.onVehicle(entered)
    }
}
