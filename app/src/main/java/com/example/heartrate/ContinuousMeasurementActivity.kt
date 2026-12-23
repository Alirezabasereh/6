package com.example.heartrate

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.abs

/**
 * Same screen and finger logic as the normal measurement, but it never ends: it keeps monitoring
 * until you leave. The ring shows the elapsed time (one lap per minute), the big number is the
 * live BPM, and Min / Avg / Max of the session are shown under the wave.
 * If the finger is lifted, the clock pauses and the session continues once the finger is back.
 * The screen stays on while monitoring. Nothing is saved to the history.
 */
class ContinuousMeasurementActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private var heartRateSensor: Sensor? = null
    private var listening = false

    private lateinit var heartIcon: ImageView
    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var progressRow: View
    private lateinit var statsRow: View
    private lateinit var progressRing: ProgressRingView
    private lateinit var liveBpmText: TextView
    private lateinit var statMin: TextView
    private lateinit var statAvg: TextView
    private lateinit var statMax: TextView
    private lateinit var waveView: PpgWaveView

    private var pulseAnimator: ObjectAnimator? = null
    private var pulseBpm = 0
    private val handler = Handler(Looper.getMainLooper())

    // Session state
    private var measuring = false          // finger on the sensor, time is running
    private var shown = false              // ring / stats have been revealed
    private var elapsedMs = 0L
    private var lastTickAt = 0L
    private var lastValidReadingAt = 0L
    private var count = 0
    private var sum = 0L
    private var minBpm = Int.MAX_VALUE
    private var maxBpm = 0

    private val tick = object : Runnable {
        override fun run() {
            if (!measuring) return
            val now = SystemClock.elapsedRealtime()
            elapsedMs += now - lastTickAt
            lastTickAt = now
            showElapsed()
            handler.postDelayed(this, 250L)
        }
    }

    /** No valid reading for a while = the finger is no longer on the sensor. */
    private val watchdog = object : Runnable {
        override fun run() {
            if (!measuring) return
            if (SystemClock.elapsedRealtime() - lastValidReadingAt > NO_SIGNAL_TIMEOUT_MS) {
                onFingerLost()
            } else {
                handler.postDelayed(this, 500L)
            }
        }
    }

    companion object {
        private const val REQUEST_BODY_SENSORS = 101
        private const val NO_SIGNAL_TIMEOUT_MS = 6_000L
        private const val MIN_VALID_BPM = 30
        private const val MAX_VALID_BPM = 220
        private const val TIPS_PREFS = "tips"
        private const val KEY_TIP_INDEX = "tip_index"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_continuous)
        // Monitoring for minutes: the screen must not turn off.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        heartIcon = findViewById(R.id.heartIcon)
        titleText = findViewById(R.id.titleText)
        subtitleText = findViewById(R.id.subtitleText)
        progressRow = findViewById(R.id.progressRow)
        statsRow = findViewById(R.id.statsRow)
        progressRing = findViewById(R.id.progressRing)
        liveBpmText = findViewById(R.id.liveBpmText)
        statMin = findViewById(R.id.statMin)
        statAvg = findViewById(R.id.statAvg)
        statMax = findViewById(R.id.statMax)
        waveView = findViewById(R.id.waveView)

        findViewById<View>(R.id.backButton).setOnClickListener { finish() }
        showNextTip()

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        heartRateSensor = findHeartRateSensor()

        waveView.setSignalActive(false)
        waveView.start()
        startPulseAnimation(800L)

        if (heartRateSensor == null) {
            showFailure(R.string.no_sensor)
            return
        }
        checkPermissionAndStart()
    }

    private fun showNextTip() {
        val tips = resources.getStringArray(R.array.heart_tips)
        if (tips.isEmpty()) return
        val prefs = getSharedPreferences(TIPS_PREFS, MODE_PRIVATE)
        val index = if (prefs.contains(KEY_TIP_INDEX)) {
            (prefs.getInt(KEY_TIP_INDEX, 0) + 1) % tips.size
        } else {
            java.util.Random().nextInt(tips.size)
        }
        prefs.edit().putInt(KEY_TIP_INDEX, index).apply()
        findViewById<TextView>(R.id.tipText).text = tips[index]
    }

    private fun findHeartRateSensor(): Sensor? {
        sensorManager.getDefaultSensor(Sensor.TYPE_HEART_RATE)?.let { return it }
        return sensorManager.getSensorList(Sensor.TYPE_ALL).firstOrNull {
            val name = it.name.lowercase(Locale.US)
            val type = it.stringType.lowercase(Locale.US)
            name.contains("heart") || name.contains("hrm") ||
                    type.contains("heart") || type.contains("hrm")
        }
    }

    private fun checkPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.BODY_SENSORS), REQUEST_BODY_SENSORS
            )
        } else {
            startListening()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_BODY_SENSORS) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startListening()
            } else {
                showFailure(R.string.no_permission)
            }
        }
    }

    private fun startListening() {
        if (listening) return
        listening = sensorManager.registerListener(
            this, heartRateSensor, SensorManager.SENSOR_DELAY_FASTEST
        )
        if (listening) subtitleText.setText(R.string.place_finger) else showFailure(R.string.no_sensor)
    }

    private fun stopListening() {
        if (listening) {
            sensorManager.unregisterListener(this)
            listening = false
        }
    }

    private fun showFailure(messageRes: Int) {
        waveView.stop()
        pulseAnimator?.cancel()
        titleText.setText(R.string.measure_failed)
        subtitleText.setText(messageRes)
    }

    // ---------- Session ----------

    /** Finger on + valid reading: reveal the ring and stats the first time, then (re)start the clock. */
    private fun startOrResume() {
        measuring = true
        subtitleText.setText(R.string.finger_detected)
        if (!shown) {
            shown = true
            for (v in listOf(progressRow, statsRow)) {
                v.alpha = 0f
                v.visibility = View.VISIBLE
                v.animate().alpha(1f).setDuration(250L).start()
            }
        }
        lastTickAt = SystemClock.elapsedRealtime()
        handler.removeCallbacks(tick)
        handler.post(tick)
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, 500L)
    }

    /** Finger lifted: pause the clock and ask for the finger again; the session continues afterwards. */
    private fun onFingerLost() {
        if (!measuring) return
        measuring = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(watchdog)
        liveBpmText.setText(R.string.live_bpm_placeholder)
        subtitleText.setText(R.string.hold_steady)
        waveView.setSignalActive(false)
    }

    private fun showElapsed() {
        val totalSeconds = (elapsedMs / 1000L).toInt()
        progressRing.setCenterText(String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60))
        // One full lap of the ring per minute.
        progressRing.setProgress((elapsedMs % 60_000L) / 60_000f)
    }

    private fun addReading(bpm: Int) {
        count++
        sum += bpm
        if (bpm < minBpm) minBpm = bpm
        if (bpm > maxBpm) maxBpm = bpm
        statMin.text = "$minBpm"
        statAvg.text = "${(sum / count).toInt()}"
        statMax.text = "$maxBpm"
    }

    // ---------- Sensor callbacks ----------

    override fun onSensorChanged(event: SensorEvent?) {
        event ?: return
        val bpm = event.values.getOrNull(0)?.toInt() ?: return

        // No contact reported by the sensor (or a zero value): the finger is not on it.
        if (event.accuracy == SensorManager.SENSOR_STATUS_NO_CONTACT || bpm <= 0) {
            if (measuring) onFingerLost()
            return
        }
        if (bpm < MIN_VALID_BPM || bpm > MAX_VALID_BPM) return

        lastValidReadingAt = SystemClock.elapsedRealtime()
        addReading(bpm)
        if (!measuring) startOrResume()
        liveBpmText.text = "$bpm"

        waveView.setSignalActive(true)
        waveView.setBpm(bpm)
        updatePulseAnimation(bpm)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        when {
            accuracy == SensorManager.SENSOR_STATUS_NO_CONTACT -> if (measuring) onFingerLost()
            accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_LOW -> {
                subtitleText.setText(R.string.finger_detected)
                waveView.setSignalActive(true)
            }
        }
    }

    // ---------- Heart icon animation ----------

    private fun startPulseAnimation(periodMs: Long) {
        pulseAnimator?.cancel()
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            heartIcon,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.15f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.15f, 1f)
        ).apply {
            duration = periodMs
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
    }

    private fun updatePulseAnimation(bpm: Int) {
        if (abs(bpm - pulseBpm) < 3) return
        pulseBpm = bpm
        startPulseAnimation((60_000L / bpm).coerceIn(300L, 1500L))
    }

    /** Leaving the screen ends the monitoring so the sensor isn't left running. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopListening()
        handler.removeCallbacksAndMessages(null)
        pulseAnimator?.cancel()
        waveView.stop()
    }
}
