package com.metrokeyboard

import android.content.Context
import android.content.ContextWrapper
import com.metrokeyboard.engine.Tinyfix
import com.metrokeyboard.engine.UserHistory
import com.metrokeyboard.ime.Engines
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The shared engines: the worker thread, resetting what was learned, handing out tinyfix. */
class EnginesTest {
    /** a Context with just an application context and a files directory */
    private val ctx: Context = object : ContextWrapper(null) {
        val dir: File = Files.createTempDirectory("engines").toFile()
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
    }

    @Suppress("UNCHECKED_CAST")
    private fun loaded() = Engines::class.java.getDeclaredField("loaded").apply { isAccessible = true }.get(Engines) as HashMap<String, Engines.Bundle>

    private fun drainWorker() = Engines.worker.submit {}.get(5, TimeUnit.SECONDS)

    @Test fun clearingWhatWasLearnedCleansTheBundleTheKeyboardHolds() {
        val b = Engines.Bundle(Fixtures.freshDict("en"), UserHistory())
        Engines.addWord(b, "zorpify")
        synchronized(Engines) { loaded()["en"] = b }
        try {
            Engines.clearHistory(ctx, "en")
            drainWorker()
            // the keyboard's bundle is still the live one, and it is clean
            assertSame(b, Engines.peek("en"))
            assertFalse(b.history.isLearned("zorpify"))
            assertFalse(b.dict.contains("zorpify"))
            // a word added in settings afterwards reaches the keyboard's dictionary
            Engines.addWord(Engines.peek("en")!!, "blorptastic")
            assertTrue(b.dict.contains("blorptastic"))
        } finally {
            synchronized(Engines) { loaded().remove("en") }
        }
    }

    @Test fun tinyfixCallbackIsNotLostWhenTheLoadFinishesMeanwhile() {
        val field = Engines::class.java.getDeclaredField("tinyfix").apply { isAccessible = true }
        val waiting = Engines::class.java.getDeclaredField("tinyfixWaiting").apply { isAccessible = true }
        val tf: Tinyfix = TinyfixInputTest.tinyfix
        val got = AtomicReference<Tinyfix>()
        try {
            val caller: Thread
            synchronized(Engines) {
                caller = Thread { Engines.tinyfix(ctx) { got.set(it) } }.apply { start() }
                // the caller waits for the lock the load publishes under ...
                val deadline = System.currentTimeMillis() + 5_000
                while (caller.state != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) Thread.sleep(1)
                // ... while the load finishes: tinyfix is set and the waiting callbacks are taken
                field.set(Engines, tf)
                (waiting.get(Engines) as MutableList<*>).clear()
            }
            caller.join(5_000)
            assertSame(tf, got.get())
        } finally {
            field.set(Engines, null)
        }
    }

    @Test fun aFailingWorkerTaskIsDroppedAndTheWorkerGoesOn() {
        val uncaught = AtomicReference<Throwable>()
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught.set(e) }
        try {
            val failed = AtomicReference<Thread>()
            Engines.worker.execute {
                failed.set(Thread.currentThread())
                throw IllegalStateException("broken task")
            }
            val next = Engines.worker.submit<Thread> { Thread.currentThread() }.get(5, TimeUnit.SECONDS)
            failed.get().join(500)
            // on Android an uncaught exception ends the process
            assertNull(uncaught.get())
            assertSame(failed.get(), next)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(old)
        }
    }
}
