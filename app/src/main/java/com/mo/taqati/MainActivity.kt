package com.mo.taqati

import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.time.*

class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var loaded = false
    private var asked = false
    private val permissions = setOf(
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(WeightRecord::class),
        HealthPermission.getReadPermission(BodyFatRecord::class)
    )
    private val request = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { sync() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.fitsSystemWindows = true
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "TaqatiNative")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) { loaded = true; sync() }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
        EnergyRefreshWorker.schedulePeriodic(this)
    }

    override fun onResume() {
        super.onResume()
        if (loaded) sync()
        EnergyWidgetProvider.refresh(this)
        EnergyRefreshWorker.enqueue(this)
    }

    /** Receives the page's input values so the widget can compute the same score. */
    private inner class Bridge {
        @android.webkit.JavascriptInterface
        fun save(json: String) {
            try {
                TaqatiStore(this@MainActivity).saveInputs(json)
                runOnUiThread {
                    EnergyWidgetProvider.refresh(this@MainActivity)
                    EnergyRefreshWorker.enqueue(this@MainActivity)
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun set(id: String, value: Any) =
        web.evaluateJavascript("document.getElementById('$id').value='$value';update()", null)

    private fun sync() {
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) {
            toast("ثبّت أو حدّث Health Connect"); return
        }
        lifecycleScope.launch {
            try {
                val client = HealthConnectClient.getOrCreate(this@MainActivity)
                val granted = client.permissionController.getGrantedPermissions()
                if (!granted.containsAll(permissions) && !asked) {
                    asked = true
                    // Ask for the background read too, so the widget can update while the app is closed.
                    request.launch(permissions + EnergyRefreshWorker.BG_PERMISSION)
                    return@launch
                }
                val now = Instant.now()
                val zone = ZoneId.systemDefault()
                val midnight = LocalDate.now().atStartOfDay(zone).toInstant()
                if (HealthPermission.getReadPermission(StepsRecord::class) in granted) {
                    val total = client.aggregate(AggregateRequest(
                        setOf(StepsRecord.COUNT_TOTAL), TimeRangeFilter.between(midnight, now)))
                    set("steps", total[StepsRecord.COUNT_TOTAL] ?: 0L)
                }
                if (HealthPermission.getReadPermission(SleepSessionRecord::class) in granted) {
                    val nights = client.readRecords(ReadRecordsRequest(SleepSessionRecord::class,
                        TimeRangeFilter.between(midnight.minus(Duration.ofHours(12)), now)))
                        .records.filter { it.endTime.isAfter(midnight) }
                    val main = nights.maxByOrNull { Duration.between(it.startTime, it.endTime) }
                    if (main == null) toast("لا توجد بيانات نوم لليلة أمس، أدخلها يدويًا")
                    else {
                        val awake = setOf(SleepSessionRecord.STAGE_TYPE_AWAKE,
                            SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED)
                        fun asleep(s: SleepSessionRecord) =
                            Duration.between(s.startTime, s.endTime).toMinutes() -
                                s.stages.filter { it.stage in awake }
                                    .sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }
                        val naps = nights.filter {
                            it != main && it.startTime.isAfter(main.endTime) &&
                                Duration.between(it.startTime, it.endTime).toMinutes() <= 180
                        }
                        set("nap", naps.sumOf { asleep(it) })
                        val minutes = nights.filter { it !in naps }.sumOf { asleep(it) }
                        set("sleep", Math.round(minutes / 6.0) / 10.0)
                        val wake = main.endTime.atZone(zone)
                        set("wake", "%02d:%02d".format(java.util.Locale.US, wake.hour, wake.minute))
                    }
                }
                if (HealthPermission.getReadPermission(ExerciseSessionRecord::class) in granted) {
                    val sessions = client.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class,
                        TimeRangeFilter.between(midnight, now))).records
                    val strengthTypes = setOf(
                        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
                        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING,
                        ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS)
                    val light = setOf(
                        ExerciseSessionRecord.EXERCISE_TYPE_YOGA,
                        ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING)
                    val (strength, rest) = sessions.partition { it.exerciseType in strengthTypes }
                    fun total(list: List<ExerciseSessionRecord>) =
                        list.sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }
                    set("strength", total(strength))
                    set("cardio", total(rest.filter { it.exerciseType !in light }))
                }
                val info = mutableListOf<String>()
                fun can(type: kotlin.reflect.KClass<out Record>) =
                    HealthPermission.getReadPermission(type) in granted
                val today = TimeRangeFilter.between(midnight, now)
                if (can(DistanceRecord::class)) client.aggregate(AggregateRequest(
                    setOf(DistanceRecord.DISTANCE_TOTAL), today))[DistanceRecord.DISTANCE_TOTAL]
                    ?.let { info += "المسافة: %.1f كم".format(it.inKilometers) }
                if (can(TotalCaloriesBurnedRecord::class)) client.aggregate(AggregateRequest(
                    setOf(TotalCaloriesBurnedRecord.ENERGY_TOTAL), today))[TotalCaloriesBurnedRecord.ENERGY_TOTAL]
                    ?.let { info += "السعرات المحروقة: ${it.inKilocalories.toInt()}" }
                if (can(HeartRateRecord::class)) {
                    val hr = client.aggregate(AggregateRequest(
                        setOf(HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MAX), today))
                    hr[HeartRateRecord.BPM_AVG]?.let {
                        info += "متوسط النبض: $it، الأعلى: ${hr[HeartRateRecord.BPM_MAX]}" }
                }
                val month = TimeRangeFilter.between(now.minus(Duration.ofDays(30)), now)
                if (can(OxygenSaturationRecord::class)) client.readRecords(
                    ReadRecordsRequest(OxygenSaturationRecord::class, month, ascendingOrder = false, pageSize = 1))
                    .records.firstOrNull()?.let { info += "آخر أكسجين: ${it.percentage.value.toInt()}%" }
                if (can(WeightRecord::class)) client.readRecords(
                    ReadRecordsRequest(WeightRecord::class, month, ascendingOrder = false, pageSize = 1))
                    .records.firstOrNull()?.let { info += "الوزن: %.1f كجم".format(it.weight.inKilograms) }
                if (can(BodyFatRecord::class)) client.readRecords(
                    ReadRecordsRequest(BodyFatRecord::class, month, ascendingOrder = false, pageSize = 1))
                    .records.firstOrNull()?.let { info += "نسبة الدهون: ${it.percentage.value}%" }
                web.evaluateJavascript("document.getElementById('hc').innerText=" +
                    org.json.JSONObject.quote(info.joinToString("\n").ifEmpty { "لا توجد بيانات إضافية" }), null)
            } catch (e: Exception) {
                toast("تعذرت المزامنة: ${e.message}")
            }
        }
    }
}
