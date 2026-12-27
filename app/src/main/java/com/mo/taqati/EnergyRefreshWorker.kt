package com.mo.taqati

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * تحديث دوري في الخلفية: يقرأ Health Connect، يحدّث خط الأساس والحمل، يحسب المؤشرات
 * ويحدّث الويدجيت. لو القراءة الخلفية غير مسموحة يبقى آخر محفوظ كما هو (بدون تصفير).
 * كل 15 دقيقة — أقل مدة يسمح بها أندرويد للعمل الدوري.
 */
class EnergyRefreshWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        try {
            EnergyPipeline.sync(ctx, requireBackground = true)
            EnergyWidgetProvider.refresh(ctx)
        } catch (_: Exception) {
        }
        return Result.success()
    }

    companion object {
        const val BG_PERMISSION = HealthReader.BG_PERMISSION

        fun enqueue(ctx: Context) {
            try {
                WorkManager.getInstance(ctx).enqueueUniqueWork(
                    "energy-refresh", ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<EnergyRefreshWorker>().build()
                )
            } catch (_: Exception) {
            }
        }

        fun schedulePeriodic(ctx: Context) {
            try {
                WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                    "energy-periodic", ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<EnergyRefreshWorker>(15, TimeUnit.MINUTES).build()
                )
            } catch (_: Exception) {
            }
        }
    }
}
