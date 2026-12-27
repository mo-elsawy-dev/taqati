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

/**
 * الواجهة في WebView والمحرك في Kotlin:
 * الصفحة ترسل الإدخال اليدوي وتستقبل JSON النتيجة، فالصيغة الحسابية موجودة في مكان واحد.
 */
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

    private inner class Bridge {
        /** الإدخال اليدوي + التفضيلات + آخر نتيجة، عند فتح الصفحة. */
        @JavascriptInterface
        fun state(): String {
            val store = TaqatiStore(this@MainActivity)
            val o = JSONObject()
            o.put("manual", store.manualJson())
            o.put("prefs", store.prefsJson())
            o.put("result", store.resultJson())
            o.put("last_sync", store.lastSyncTime())
            return o.toString()
        }

        /** إعادة حساب فورية بعد أي إدخال يدوي، بنفس المحرك. */
        @JavascriptInterface
        fun compute(manual: String): String {
            return try {
                val store = TaqatiStore(this@MainActivity)
                store.saveManual(manual)
                val json = EnergyPipeline.compute(
                    this@MainActivity, store.manualJson(),
                    EnergyPipeline.snapshotFromJson(store.snapshotJson())
                )
                runOnUiThread { EnergyWidgetProvider.refresh(this@MainActivity) }
                json
            } catch (e: Exception) {
                "{}"
            }
        }

        @JavascriptInterface
        fun save(manual: String) {
            try {
                TaqatiStore(this@MainActivity).saveManual(manual)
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
        fun syncNow() {
            runOnUiThread { doSync(manual = true) }
        }
    }

    private fun toast(text: String) = runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }

    private fun notifyPage(ok: Boolean, result: String, message: String) {
        val payload = if (result.isBlank()) "{}" else result
        web.post {
            web.evaluateJavascript(
                "window.onNativeSync && window.onNativeSync($payload, " +
                    JSONObject.quote(message) + ", " + ok + ")",
                null
            )
        }
    }

    private fun doSync(manual: Boolean) {
        if (syncing) {
            if (manual) notifyPage(false, "", "جارٍ المزامنة بالفعل")
            return
        }
        lifecycleScope.launch {
            syncing = true
            try {
                syncInternal(manual)
            } catch (e: Exception) {
                toast("تعذرت المزامنة: ${e.message}")
                if (manual) notifyPage(false, "", "تعذرت المزامنة")
            } finally {
                syncing = false
            }
        }
    }

    private suspend fun syncInternal(manual: Boolean) {
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) {
            toast("ثبّت أو حدّث Health Connect")
            if (manual) notifyPage(false, "", "Health Connect غير متاح")
            return
        }
        val client = HealthConnectClient.getOrCreate(this)
        val granted = client.permissionController.getGrantedPermissions()
        if (!granted.containsAll(HealthReader.permissions()) && !asked) {
            asked = true
            request.launch(HealthReader.permissions() + HealthReader.BG_PERMISSION)
            if (manual) notifyPage(false, "", "محتاج موافقة أذونات Health Connect")
            return
        }

        val json = EnergyPipeline.sync(this, requireBackground = false)
        if (json == null) {
            // مفيش قراءة: نعرض آخر نتيجة محفوظة بدل ما نعرض أصفار
            if (manual) notifyPage(false, "", "Health Connect غير متاح أو غير مسموح")
            return
        }
        EnergyWidgetProvider.refresh(this)
        notifyPage(true, json, if (manual) "تمت المزامنة مع Samsung Health" else "")
    }
}
