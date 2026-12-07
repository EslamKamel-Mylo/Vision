package com.mylo.vision.sample.nid

import android.content.Context
import com.chuckerteam.chucker.api.ChuckerCollector
import com.chuckerteam.chucker.api.ChuckerInterceptor
import com.chuckerteam.chucker.api.RetentionManager
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp

@Volatile private var engine: HttpClientEngine? = null

/**
 * The OkHttp engine the verify client uses, with Chucker attached so debug builds can inspect every
 * request to the ClariVision server (open it from the Chucker notification or launcher shortcut).
 * Release builds link Chucker's no-op artifact: the interceptor passes requests through untouched.
 *
 * One engine for the process: a Ktor client never closes an engine it was given, so closing each
 * ClariVisionVerifyClient leaves this one (and its connection pool) for the next verification.
 */
internal fun verifyEngine(context: Context): HttpClientEngine =
    engine ?: synchronized(::verifyEngine) {
        engine ?: run {
            val app = context.applicationContext
            val chucker = ChuckerInterceptor.Builder(app)
                .collector(ChuckerCollector(app, showNotification = true, retentionPeriod = RetentionManager.Period.ONE_DAY))
                // Uploads are ID card photos: keep bodies short in the log.
                .maxContentLength(250_000L)
                // The demo API key and the upload tokens stay out of the log.
                .redactHeaders("Authorization")
                .build()
            OkHttp.create { addInterceptor(chucker) }.also { engine = it }
        }
    }
