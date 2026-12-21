package com.metrokeyboard.ime

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import com.metrokeyboard.engine.OtpCodes

/**
 * Direct / sideload build: reads one-time verification codes from recent text messages (last 10 min)
 * into memory only (never stored, backed up or sent). Play Store builds replace this file with a no-op
 * stub and omit READ_SMS from the manifest.
 */
object SmsSupport {
    const val ENABLED = true
    const val PERMISSION = Manifest.permission.READ_SMS
    const val CODE_FRESH_MS = 10 * 60_000L

    data class Code(val code: String, val id: Long, val time: Long)

    private val main = Handler(Looper.getMainLooper())
    @Volatile var latestCode: Code? = null
        private set
    private val usedCodes = HashSet<Long>()
    private var smsObserver: ContentObserver? = null
    var onCode: (() -> Unit)? = null

    fun isOn(ctx: Context, p: SharedPreferences): Boolean =
        p.getBoolean(Prefs.SMS_CODES, true) && PhoneData.hasPermission(ctx, PERMISSION)

    fun freshCode(now: Long = System.currentTimeMillis()): Code? =
        latestCode?.takeIf { now - it.time in 0 until CODE_FRESH_MS && it.id !in usedCodes }

    fun markUsed(code: Code) { usedCodes += code.id }

    fun watch(ctx: Context) {
        val app = ctx.applicationContext
        if (smsObserver == null) {
            val o = object : ContentObserver(main) { override fun onChange(selfChange: Boolean) { scan(app) } }
            runCatching { app.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, o) }
                .onSuccess { smsObserver = o }
        }
        scan(app)
    }

    fun stop(ctx: Context) {
        smsObserver?.let { runCatching { ctx.applicationContext.contentResolver.unregisterContentObserver(it) } }
        smsObserver = null
    }

    fun forget(ctx: Context) {
        stop(ctx)
        latestCode = null
        usedCodes.clear()
    }

    private fun scan(app: Context) {
        Engines.worker.execute {
            val found = runCatching { readLatest(app) }.getOrNull()
            main.post {
                if (found != null && found != latestCode) {
                    latestCode = found
                    onCode?.invoke()
                }
            }
        }
    }

    private fun readLatest(app: Context): Code? {
        val since = System.currentTimeMillis() - CODE_FRESH_MS
        app.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} > ?", arrayOf(since.toString()),
            "${Telephony.Sms.DATE} DESC",
        )?.use { c ->
            var n = 0
            while (c.moveToNext() && n++ < 10) {
                val code = OtpCodes.extract(c.getString(1) ?: continue) ?: continue
                return Code(code, c.getLong(0), c.getLong(2))
            }
        }
        return null
    }
}
