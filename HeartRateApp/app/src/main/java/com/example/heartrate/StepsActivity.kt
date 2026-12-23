package com.example.heartrate

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Locale

/** Steps page: 7-day strip, selected-day details, hourly chart and weekly summary. */
class StepsActivity : AppCompatActivity() {

    private lateinit var stepUpdater: StepLiveUpdater

    private lateinit var dayStrip: DayStripView
    private lateinit var dateText: TextView
    private lateinit var stepsValueText: TextView
    private lateinit var goalBar: PillProgressView
    private lateinit var targetText: TextView
    private lateinit var distanceText: TextView
    private lateinit var kcalText: TextView
    private lateinit var hourlyChart: HourlyBarChartView
    private lateinit var detailsCard: LinearLayout
    private lateinit var weekCard: LinearLayout

    private var days: List<DayData> = emptyList()
    private var selected = -1
    private val numberFormat = NumberFormat.getIntegerInstance(Locale.US)

    private var lastShownDay = -1L
    private val stepsAnim = NumberAnimator { stepsValueText.text = numberFormat.format(it) }
    private val distanceAnim = NumberAnimator(30L) {
        distanceText.text = String.format(Locale.US, "%.2f", it / 100f)
    }
    private val kcalAnim = NumberAnimator(120L) { kcalText.text = numberFormat.format(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_steps)

        dayStrip = findViewById(R.id.dayStrip)
        dateText = findViewById(R.id.dateText)
        stepsValueText = findViewById(R.id.stepsValueText)
        goalBar = findViewById(R.id.goalBar)
        targetText = findViewById(R.id.targetText)
        distanceText = findViewById(R.id.distanceText)
        kcalText = findViewById(R.id.kcalText)
        hourlyChart = findViewById(R.id.hourlyChart)
        detailsCard = findViewById(R.id.detailsCard)
        weekCard = findViewById(R.id.weekCard)

        goalBar.setColors(
            ContextCompat.getColor(this, R.color.range_track),
            ContextCompat.getColor(this, R.color.step_green)
        )

        // At midnight the strip moves on to the new day (steps reset to 0 for the new day).
        stepUpdater = StepLiveUpdater(this, onNewDay = { selected = -1 }) { reload() }

        findViewById<View>(R.id.backButton).setOnClickListener { finish() }
        findViewById<View>(R.id.menuButton).setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menu.add(0, 1, 0, R.string.step_settings)
            popup.setOnMenuItemClickListener {
                startActivity(android.content.Intent(this, SettingsActivity::class.java))
                true
            }
            popup.show()
        }
        dayStrip.onDaySelected = { index ->
            selected = index
            showSelectedDay()
        }
    }

    override fun onResume() {
        super.onResume()
        stepUpdater.start()
        reload()
    }

    override fun onPause() {
        super.onPause()
        stepUpdater.stop()
    }

    /** Re-reads the stored data; keeps the selected day (defaults to today). */
    private fun reload() {
        days = StepTracker.currentWeek(this)
        if (selected !in days.indices || days[selected].future) selected = days.indexOfLast { !it.future }
        dayStrip.setData(days, StepTracker.getGoal(this), selected)
        showSelectedDay()
        showWeekSummary()
    }

    private fun showSelectedDay() {
        val day = days.getOrNull(selected) ?: return
        val goal = StepTracker.getGoal(this)
        val stats = StepTracker.stats(this, day.steps)

        dayStrip.setData(days, goal, selected)
        dateText.text = SimpleDateFormat("EEE, d MMMM", Locale.US).format(day.dayStart)
        // Count smoothly while the same day is shown; switching to another day shows it directly.
        val animate = day.dayStart == lastShownDay
        lastShownDay = day.dayStart
        stepsAnim.set(day.steps, animate)
        goalBar.setProgress(day.steps.toFloat() / goal)
        targetText.text = getString(R.string.target_format, numberFormat.format(goal))
        distanceAnim.set(Math.round(stats.distanceKm * 100f), animate)
        kcalAnim.set(stats.calories, animate)
        hourlyChart.setData(day.hourly)

        fillRows(
            detailsCard, listOf(
                getString(R.string.row_active_time) to getString(R.string.mins_value, stats.activeMinutes),
                getString(R.string.row_avg_speed) to getString(
                    R.string.speed_value, String.format(Locale.US, "%.1f", stats.avgSpeedKmh)
                )
            )
        )
    }

    /** This week only (from the first day of the week up to today); it starts from zero every week. */
    private fun showWeekSummary() {
        val goal = StepTracker.getGoal(this)
        val elapsed = days.filter { !it.future }
        val total = elapsed.sumOf { it.steps }
        val best = elapsed.maxByOrNull { it.steps }
        val reached = elapsed.count { it.steps >= goal }
        fillRows(
            weekCard, listOf(
                getString(R.string.row_daily_avg) to
                        getString(R.string.steps_value, numberFormat.format(total / elapsed.size.coerceAtLeast(1))),
                getString(R.string.row_best_day) to
                        if (best != null && best.steps > 0)
                            getString(R.string.steps_value, numberFormat.format(best.steps))
                        else "--",
                getString(R.string.row_goal_days) to
                        getString(R.string.days_value, reached, elapsed.size.coerceAtLeast(1))
            )
        )
    }

    private fun fillRows(container: LinearLayout, rows: List<Pair<String, String>>) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)
        rows.forEachIndexed { i, (label, value) ->
            val row = inflater.inflate(R.layout.item_info_row, container, false)
            row.findViewById<TextView>(R.id.infoLabel).text = label
            row.findViewById<TextView>(R.id.infoValue).text = value
            if (i == rows.lastIndex) row.findViewById<View>(R.id.infoDivider).visibility = View.GONE
            container.addView(row)
        }
    }
}
