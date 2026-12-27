package com.mo.taqati

import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var loaded = false
    private var asked = false
    private var syncing = false

    private val request = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { doSync(manual = true) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.fitsSystemWindows = true
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "TaqatiNative")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                loaded = true
                doSync(manual = false)
            }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
        EnergyRefreshWorker.schedulePeriodic(this)
    }

    override fun onResume() {
        super.onResume()
        if (loaded) doSync(manual = false)
        EnergyWidgetProvider.refresh(this)
        EnergyRefreshWorker.enqueue(this)
    }

    /** Bridge between the page and the app: saved inputs, card order, and a manual sync. */
    private inner class Bridge {
        @JavascriptInterface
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

        @JavascriptInterface
        fun savePrefs(json: String) {
            try {
                TaqatiStore(this@MainActivity).savePrefs(json)
            } catch (e: Exception) {
            }
        }

        @JavascriptInterface
        fun prefs(): String = try {
            TaqatiStore(this@MainActivity).prefsJson()
        } catch (e: Exception) {
            "{}"
        }

        @JavascriptInterface
        fun syncNow() {
            runOnUiThread { doSync(manual = true) }
        }
    }

    private fun toast(text: String) = runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }

    private fun set(id: String, value: Any) =
        web.evaluateJavascript("document.getElementById('$id').value='$value';update()", null)

    private fun notifyPage(ok: Boolean, live: Boolean, message: String) {
        val json = JSONObject()
            .put("ok", ok)
            .put("live", live)
            .put("time", SimpleDateFormat("HH:mm", Locale.US).format(Date()))
            .put("message", message)
            .toString()
        web.post { web.evaluateJavascript("window.onNativeSync && window.onNativeSync($json)", null) }
    }

    private fun doSync(manual: Boolean) {
        if (syncing) {
            if (manual) notifyPage(false, false, "جارٍ المزامنة بالفعل")
            return
        }
        lifecycleScope.launch {
            syncing = true
            try {
                syncInternal(manual)
            } catch (e: Exception) {
                toast("تعذرت المزامنة: ${e.message}")
                if (manual) notifyPage(false, false, "تعذرت المزامنة")
            } finally {
                syncing = false
            }
        }
    }

    private suspend fun syncInternal(manual: Boolean) {
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) {
            toast("ثبّت أو حدّث Health Connect")
            if (manual) notifyPage(false, false, "Health Connect غير متاح")
            return
        }
        val client = HealthConnectClient.getOrCreate(this)
        val granted = client.permissionController.getGrantedPermissions()
        if (!granted.containsAll(HealthReader.permissions()) && !asked) {
            asked = true
            // Ask for the background read too, so the widget and the 15-minute sync work while the app is closed.
            request.launch(HealthReader.permissions() + HealthReader.BG_PERMISSION)
            if (manual) notifyPage(false, false, "محتاج موافقة أذونات Health Connect")
            return
        }

        val snap = HealthReader.read(this, requireBackground = false)
        if (snap == null) {
            if (manual) notifyPage(false, false, "Health Connect غير متاح")
            return
        }
        snap.steps?.let { set("steps", it) }
        snap.nap?.let { set("nap", it) }
        snap.cardio?.let { set("cardio", it) }
        snap.strength?.let { set("strength", it) }
        snap.sleepHours?.let { set("sleep", it) }
        snap.wakeMinutes?.let {
            set("wake", "%02d:%02d".format(Locale.US, it / 60, it % 60))
        }
        if (snap.sleepHours == null && manual) toast("لا توجد بيانات نوم لليلة أمس، أدخلها يدويًا")

        val info = snap.info.joinToString("\n").ifEmpty { "لا توجد بيانات إضافية" }
        web.evaluateJavascript("document.getElementById('hc').innerText=" +
            JSONObject.quote(info), null)

        // Record the reading right away so the widget matches what the page shows.
        val store = TaqatiStore(this)
        val inputs = store.inputs()
        val now = LocalDateTime.now()
        val score = EnergyCalc.score(
            snap.sleepHours ?: inputs.sleepHours,
            snap.wakeMinutes ?: inputs.wakeMinutes,
            inputs.quality,
            snap.steps ?: inputs.steps,
            snap.nap ?: inputs.nap,
            inputs.work,
            snap.cardio ?: inputs.cardio,
            snap.strength ?: inputs.strength,
            inputs.rpe,
            now
        )
        val day = if (now.hour * 60 + now.minute < (snap.wakeMinutes ?: inputs.wakeMinutes))
            now.toLocalDate().minusDays(1) else now.toLocalDate()
        val live = snap.steps != null || snap.sleepHours != null || snap.cardio != null
        store.recordSnapshot(score, System.currentTimeMillis(), day.toString(), live)
        store.setLastSync(System.currentTimeMillis(), live)
        EnergyWidgetProvider.refresh(this)
        if (manual) notifyPage(true, live, if (live) "تمت المزامنة مع Samsung Health" else "لا توجد قراءة مباشرة، الأرقام المحفوظة")
    }
}
