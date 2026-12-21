package com.metrokeyboard.ime

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import com.metrokeyboard.engine.Contact
import com.metrokeyboard.engine.ContactBook

/**
 * What the keyboard reads from the phone itself, behind its own setting and permission:
 * the contacts ("@" and a name, see [com.metrokeyboard.engine.InputLogic]). Held in memory only:
 * never written to a file, never backed up, never sent anywhere.
 */
object PhoneData {
    private val main = Handler(Looper.getMainLooper())

    fun hasPermission(ctx: Context, perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    fun contactsOn(ctx: Context, p: SharedPreferences) =
        p.getBoolean(Prefs.MENTIONS, true) && hasPermission(ctx, Manifest.permission.READ_CONTACTS)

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

    private const val MAX_CONTACTS = 20_000
}
