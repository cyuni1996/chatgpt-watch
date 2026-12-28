package org.watchchat.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import kotlin.math.roundToInt

internal class WatchActions(private val context: Context, private val ui: Handler) {
    companion object {
        const val HEART_PERMISSION_REQUEST = 2
        private const val HEART_TIMEOUT_MS = 30_000L

        fun failure(message: String) = JSONObject().put("ok", false).put("error", message)
        fun success() = JSONObject().put("ok", true).put("measuredAt", Instant.now().toString())
    }

    private var stopMeasurement: (() -> Unit)? = null
    val measuring: Boolean get() = stopMeasurement != null

    fun permitted(): Boolean =
        context.checkSelfPermission(Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED

    fun cancel() {
        stopMeasurement?.invoke()
        stopMeasurement = null
    }

    fun execute(action: String, complete: (JSONObject) -> Unit) {
        when (action) {
            "status" -> complete(status())
            "heart-rate" -> measureHeartRate(complete)
            "vibrate" -> complete(vibrate())
            "sensors" -> sampleSensors(complete)
            else -> complete(failure("此版本不支持该手表指令"))
        }
    }

    private fun status(): JSONObject {
        val reading = success().put("system", JSONObject()
            .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
            .put("android", Build.VERSION.RELEASE).put("api", Build.VERSION.SDK_INT)
            .put("firmware", Build.VERSION.INCREMENTAL))
        val network = context.getSystemService(ConnectivityManager::class.java)
        val transport = network?.getNetworkCapabilities(network.activeNetwork)
        val audio = context.getSystemService(AudioManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        reading.put("device", JSONObject()
            .put("wifi", transport?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
            .put("cellular", transport?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true)
            .put("airplaneMode", Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
            .put("powerSave", power?.isPowerSaveMode == true)
            .put("screenInteractive", power?.isInteractive == true)
            .put("mediaVolume", audio?.getStreamVolume(AudioManager.STREAM_MUSIC))
            .put("mediaMaxVolume", audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)))
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return reading
        val info = JSONObject()
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        if (level in 0..scale && scale > 0) info.put("percent", (100.0 * level / scale).roundToInt())
        if (battery.hasExtra(BatteryManager.EXTRA_STATUS)) {
            val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            info.put("status", when (status) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
                BatteryManager.BATTERY_STATUS_FULL -> "full"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not-charging"
                else -> "unknown"
            })
        }
        if (battery.hasExtra(BatteryManager.EXTRA_TEMPERATURE)) {
            info.put("temperatureC", battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
        }
        val voltage = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        if (voltage > 0) info.put("voltageMv", voltage)
        return reading.put("battery", info)
    }

    fun open(launcher: Context, target: String): JSONObject {
        val intent = when (target) {
            "watchchat" -> Intent(launcher, MainActivity::class.java)
            "settings" -> Intent(Settings.ACTION_SETTINGS)
            "sleep" -> Intent().setClassName("com.xiaomi.miwear.sleep", "com.xiaomi.miwear.sleep.activity.SleepActivity")
            else -> {
                if (target.length > 150 || !target.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) {
                    return failure("应用包名无效")
                }
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(target)
            }
        }
        return try {
            if (launcher !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            launcher.startActivity(intent)
            success().put("target", target)
        } catch (_: android.content.ActivityNotFoundException) {
            failure("这块手表没有该应用的可打开页面")
        } catch (_: SecurityException) {
            failure("手表系统拒绝打开该页面")
        }
    }

    private data class SensorReading(val type: Int, val name: String, val unit: String)

    private fun sampleSensors(complete: (JSONObject) -> Unit) {
        val manager = context.getSystemService(SensorManager::class.java)
        if (manager == null) {
            complete(failure("手表传感器服务不可用"))
            return
        }
        val types = listOf(
            SensorReading(Sensor.TYPE_ACCELEROMETER, "accelerometer", "m/s²"),
            SensorReading(Sensor.TYPE_GYROSCOPE, "gyroscope", "rad/s"),
            SensorReading(Sensor.TYPE_LIGHT, "ambientLight", "lx"),
            SensorReading(Sensor.TYPE_PRESSURE, "airPressure", "hPa"),
            SensorReading(Sensor.TYPE_MAGNETIC_FIELD, "magneticField", "µT")
        )
        val listeners = mutableListOf<SensorEventListener>()
        val values = JSONObject()
        val timeout = Runnable {
            cancel()
            complete(if (values.length() == 0) failure("未收到手表传感器数据") else success().put("sensors", values))
        }
        stopMeasurement = {
            ui.removeCallbacks(timeout)
            listeners.forEach { manager.unregisterListener(it) }
        }
        for ((type, name, unit) in types) {
            val sensor = manager.getDefaultSensor(type) ?: continue
            val listener = object : SensorEventListener {
                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
                override fun onSensorChanged(event: SensorEvent) {
                    if (!values.has(name) && event.values.all { it.isFinite() }) {
                        values.put(name, JSONObject().put("unit", unit)
                            .put("values", JSONArray(event.values.map { it.toDouble() })))
                    }
                }
            }
            if (manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, ui)) {
                listeners.add(listener)
            }
        }
        ui.postDelayed(timeout, 1800L)
    }

    @Suppress("DEPRECATION")
    private fun vibrate(): JSONObject {
        val vibrator = context.getSystemService(Vibrator::class.java)
        if (vibrator?.hasVibrator() != true) return failure("此手表不支持振动")
        vibrator.vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE))
        return success()
    }

    private fun measureHeartRate(complete: (JSONObject) -> Unit) {
        if (!permitted()) {
            complete(failure("请在手表 WatchChat 的「设备控制」中授权心率"))
            return
        }
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_HEART_RATE, false)
            ?: manager?.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        if (manager == null || sensor == null) {
            complete(failure("此手表未提供心率传感器"))
            return
        }
        var active = true
        fun finish(result: JSONObject) {
            if (!active) return
            cancel()
            complete(result)
        }
        val timeout = Runnable { finish(failure("未测到有效心率，请戴紧手表后重试")) }
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

            override fun onSensorChanged(event: SensorEvent) {
                val bpm = event.values.firstOrNull() ?: return
                if (event.accuracy > SensorManager.SENSOR_STATUS_UNRELIABLE && bpm.isFinite() && bpm > 0) {
                    finish(success().put("bpm", bpm.roundToInt()))
                }
            }
        }
        if (!manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, ui)) {
            complete(failure("手表暂时无法启动心率传感器"))
            return
        }
        stopMeasurement = {
            active = false
            ui.removeCallbacks(timeout)
            manager.unregisterListener(listener)
        }
        ui.postDelayed(timeout, HEART_TIMEOUT_MS)
    }
}
