package com.metrokeyboard.ime

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import com.metrokeyboard.engine.Contact
import com.metrokeyboard.engine.ContactBook
import com.metrokeyboard.engine.OtpCodes

/**
 * What the keyboard reads from the phone itself, each behind its own setting and permission:
 * the contacts ("@" and a name, see [com.metrokeyboard.engine.InputLogic]) and the one-time codes
 * of text messages that just arrived. Both are held in memory only: never written to a file,
 * never backed up, never sent anywhere.
 */
object PhoneData {
    private val main = Handler(Looper.getMainLooper())

    fun hasPermission(ctx: Context, perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    fun contactsOn(ctx: Context, p: SharedPreferences) =
        p.getBoolean(Prefs.MENTIONS, true) && hasPermission(ctx, Manifest.permission.READ_CONTACTS)

    fun smsCodesOn(ctx: Context, p: SharedPreferences) =
        p.getBoolean(Prefs.SMS_CODES, true) && hasPermission(ctx, Manifest.permission.READ_SMS)

    // ------------------------------------------------------------------ contacts

    val contacts = ContactBook()
    @Volatile private var contactsDirty = true
    private var contactsObserver: ContentObserver? = null

    /** (re)reads the contacts on [Engines.worker] when they changed since the last read */
    fun refreshContacts(ctx: Context) {
        val app = ctx.applicationContext
        if (contactsObserver == null) {
            val o = object : ContentObserver(main) { override fun onChange(selfChange: Boolean) { contactsDirty = true } }
            runCatching { app.contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, o) }
                .onSuccess { contactsObserver = o }
        }
        if (!contactsDirty) return
        contactsDirty = false
        Engines.worker.execute {
            val list = runCatching { readContacts(app) }.getOrElse { contactsDirty = true; return@execute }
            contacts.replace(list)
        }
    }

    /** the setting went off: the contacts are dropped from memory */
    fun forgetContacts(ctx: Context) {
        contactsObserver?.let { runCatching { ctx.applicationContext.contentResolver.unregisterContentObserver(it) } }
        contactsObserver = null
        contacts.replace(emptyList())
        contactsDirty = true
    }

    private fun readContacts(ctx: Context): List<Contact> {
        val out = ArrayList<Contact>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.STARRED,
            ),
            null, null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY + " ASC",
        )?.use { c ->
            while (c.moveToNext() && out.size < MAX_CONTACTS) {
                val name = c.getString(0)?.trim().orEmpty()
                val number = c.getString(1)?.trim().orEmpty()
                if (name.isNotEmpty() && number.isNotEmpty()) out += Contact(name, number, c.getInt(2) != 0)
            }
        }
        return out
    }

    // ------------------------------------------------------------------ one-time codes from text messages

    /** a code found in a message: [id] of the message, [time] it arrived (ms since the epoch) */
    data class Code(val code: String, val id: Long, val time: Long)

    @Volatile var latestCode: Code? = null
        private set
    /** codes already typed with the chip (by message): they aren't offered again */
    private val usedCodes = HashSet<Long>()
    private var smsObserver: ContentObserver? = null
    /** called on the main thread when [latestCode] changes */
    var onCode: (() -> Unit)? = null

    /** the code to offer now: from a message of the last [CODE_FRESH_MS], not used yet */
    fun freshCode(now: Long = System.currentTimeMillis()): Code? =
        latestCode?.takeIf { now - it.time in 0 until CODE_FRESH_MS && it.id !in usedCodes }

    fun markUsed(code: Code) { usedCodes += code.id }

    /** looks for a code now and while the keyboard shows (a message arriving updates the chip) */
    fun watchSms(ctx: Context) {
        val app = ctx.applicationContext
        if (smsObserver == null) {
            val o = object : ContentObserver(main) { override fun onChange(selfChange: Boolean) { scanSms(app) } }
            runCatching { app.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, o) }
                .onSuccess { smsObserver = o }
        }
        scanSms(app)
    }

    fun stopWatchingSms(ctx: Context) {
        smsObserver?.let { runCatching { ctx.applicationContext.contentResolver.unregisterContentObserver(it) } }
        smsObserver = null
    }

    /** the setting went off: nothing about messages is kept */
    fun forgetCodes(ctx: Context) {
        stopWatchingSms(ctx)
        latestCode = null
        usedCodes.clear()
    }

    private fun scanSms(app: Context) {
        Engines.worker.execute {
            val found = runCatching { readLatestCode(app) }.getOrNull()
            main.post {
                // no code now keeps the last one: it runs out by itself (see freshCode)
                if (found != null && found != latestCode) {
                    latestCode = found
                    onCode?.invoke()
                }
            }
        }
    }

    /** the newest message of the last [CODE_FRESH_MS] that holds a code */
    private fun readLatestCode(app: Context): Code? {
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

    /** a code is offered this long after its message arrived */
    const val CODE_FRESH_MS = 10 * 60_000L
    private const val MAX_CONTACTS = 20_000
}
