package com.classradar.app.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 真实硬件传感器控制器：摇一摇盲标 + 桌面扣放沉浸护盾。
 * 所有传感器均做空值降级处理，无对应硬件的设备不会崩溃。
 */
class ClassroomSensorController(
    context: Context,
    private val onShakeBlindMark: () -> Unit,
    private val onDeskGuardChanged: (Boolean) -> Unit
) : SensorEventListener {

    private companion object {
        const val SHAKE_THRESHOLD = 11.5
        const val SHAKE_WINDOW_MS = 450L
        const val SHAKE_COOLDOWN_MS = 2500L
        const val DESK_TRIGGER_MS = 600L
        const val DESK_RECOVER_MS = 350L
        const val FACE_DOWN_Z = -7.5f
        const val PROXIMITY_NEAR_CAP = 3f
    }

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val proximity = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)

    private var shakeEnabled = false
    private var deskGuardEnabled = false
    private var registered = false

    var isDeskGuardActive: Boolean = false
        private set

    // 桌面护盾：条件成立/恢复都需要持续一段时间，避免瞬时抖动反复切换
    private var faceDown = false
    private var proximityNear = false
    private var deskConditionSince = 0L
    private var deskRecoverSince = 0L

    // 摇一摇：450ms 窗口内至少两次冲击，且 2500ms 冷却
    private val shakeHits = ArrayDeque<Long>()
    private var lastShakeTriggerMs = 0L

    fun start(shakeEnabled: Boolean, deskGuardEnabled: Boolean) {
        this.shakeEnabled = shakeEnabled
        this.deskGuardEnabled = deskGuardEnabled

        if (!shakeEnabled && !deskGuardEnabled) {
            stop()
            return
        }
        if (registered) return

        val manager = sensorManager ?: return
        var anyRegistered = false
        accelerometer?.let { sensor ->
            if (manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)) {
                anyRegistered = true
            }
        }
        proximity?.let { sensor ->
            if (manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)) {
                anyRegistered = true
            }
        }
        registered = anyRegistered
    }

    fun stop() {
        if (registered) {
            try {
                sensorManager?.unregisterListener(this)
            } catch (_: Throwable) {
            }
            registered = false
        }
        shakeEnabled = false
        deskGuardEnabled = false
        shakeHits.clear()
        lastShakeTriggerMs = 0L
        faceDown = false
        proximityNear = false
        deskConditionSince = 0L
        deskRecoverSince = 0L
        if (isDeskGuardActive) {
            isDeskGuardActive = false
            onDeskGuardChanged(false)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> handleAccelerometer(event)
            Sensor.TYPE_PROXIMITY -> handleProximity(event)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun handleAccelerometer(event: SensorEvent) {
        val x = event.values.getOrNull(0) ?: 0f
        val y = event.values.getOrNull(1) ?: 0f
        val z = event.values.getOrNull(2) ?: 0f

        if (shakeEnabled) {
            evaluateShake(x, y, z)
        }
        if (deskGuardEnabled) {
            faceDown = z < FACE_DOWN_Z
            refreshDeskGuard(SystemClock.elapsedRealtime())
        }
    }

    private fun handleProximity(event: SensorEvent) {
        if (!deskGuardEnabled) return
        val maxRange = event.sensor.maximumRange
        val distance = event.values.getOrNull(0) ?: maxRange
        proximityNear = distance < maxRange.coerceAtMost(PROXIMITY_NEAR_CAP)
        refreshDeskGuard(SystemClock.elapsedRealtime())
    }

    private fun evaluateShake(x: Float, y: Float, z: Float) {
        val norm = sqrt((x * x + y * y + z * z).toDouble())
        val linear = abs(norm - SensorManager.GRAVITY_EARTH.toDouble())
        if (linear < SHAKE_THRESHOLD) return

        val now = SystemClock.elapsedRealtime()
        while (shakeHits.isNotEmpty() && now - shakeHits.first() > SHAKE_WINDOW_MS) {
            shakeHits.removeFirst()
        }
        shakeHits.addLast(now)

        if (shakeHits.size >= 2 && now - lastShakeTriggerMs >= SHAKE_COOLDOWN_MS) {
            lastShakeTriggerMs = now
            shakeHits.clear()
            onShakeBlindMark()
        }
    }

    private fun refreshDeskGuard(now: Long) {
        val condition = deskGuardEnabled && (faceDown || proximityNear)
        if (condition) {
            deskRecoverSince = 0L
            if (deskConditionSince == 0L) {
                deskConditionSince = now
            }
            if (!isDeskGuardActive && now - deskConditionSince >= DESK_TRIGGER_MS) {
                isDeskGuardActive = true
                onDeskGuardChanged(true)
            }
        } else {
            deskConditionSince = 0L
            if (isDeskGuardActive) {
                if (deskRecoverSince == 0L) {
                    deskRecoverSince = now
                }
                if (now - deskRecoverSince >= DESK_RECOVER_MS) {
                    isDeskGuardActive = false
                    deskRecoverSince = 0L
                    onDeskGuardChanged(false)
                }
            } else {
                deskRecoverSince = 0L
            }
        }
    }
}
