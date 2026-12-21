package com.metrokeyboard.ime

import android.content.Context
import android.content.SharedPreferences

/**
 * Play Store build: SMS reading is omitted completely so the AAB carries no READ_SMS permission or
 * Telephony.Sms queries (Android 11+ Autofill handles OTP chips instead).
 */
object SmsSupport {
    const val ENABLED = false
    const val PERMISSION = ""
    const val CODE_FRESH_MS = 10 * 60_000L

    data class Code(val code: String, val id: Long, val time: Long)

    val latestCode: Code? = null
    var onCode: (() -> Unit)? = null

    fun isOn(ctx: Context, p: SharedPreferences): Boolean = false
    fun freshCode(now: Long = System.currentTimeMillis()): Code? = null
    fun markUsed(code: Code) {}
    fun watch(ctx: Context) {}
    fun stop(ctx: Context) {}
    fun forget(ctx: Context) {}
}
