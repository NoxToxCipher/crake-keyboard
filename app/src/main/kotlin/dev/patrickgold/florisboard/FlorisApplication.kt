/*
 * Copyright (C) 2021-2025 The FlorisBoard Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.core.os.UserManagerCompat
import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.ime.clipboard.ClipboardManager
import dev.patrickgold.florisboard.ime.core.SubtypeManager
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.editor.EditorInstance
import dev.patrickgold.florisboard.ime.keyboard.KeyboardManager
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.florisboard.ime.media.emoji.EmojiData
import dev.patrickgold.florisboard.ime.media.emoji.FlorisEmojiCompat
import dev.patrickgold.florisboard.ime.nlp.NlpManager
import dev.patrickgold.florisboard.ime.text.gestures.GlideTypingManager
import dev.patrickgold.florisboard.ime.theme.ThemeManager
import dev.patrickgold.florisboard.lib.cache.CacheManager
import dev.patrickgold.florisboard.lib.crashutility.CrashUtility
import dev.patrickgold.florisboard.lib.devtools.Flog
import dev.patrickgold.florisboard.lib.devtools.LogTopic
import dev.patrickgold.florisboard.lib.devtools.flogError
import dev.patrickgold.florisboard.lib.ext.ExtensionManager
import dev.patrickgold.jetpref.datastore.runtime.initAndroid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.florisboard.lib.kotlin.io.deleteContentsRecursively
import org.florisboard.lib.kotlin.tryOrNull
import org.florisboard.libnative.FlorisNative
import java.io.File
import java.lang.ref.WeakReference

/**
 * Global weak reference for the [FlorisApplication] class. This is needed as in certain scenarios an application
 * reference is needed, but the Android framework hasn't finished setting up
 */
private var FlorisApplicationReference = WeakReference<FlorisApplication?>(null)

@Suppress("unused")
class FlorisApplication : Application() {
    companion object {
        init {
            try {
                System.loadLibrary("fl_native")
            } catch (_: Exception) {
            }
        }
    }

    private val mainHandler by lazy { Handler(mainLooper) }
    private val scope = CoroutineScope(Dispatchers.Default)
    val preferenceStoreLoaded = MutableStateFlow(false)

    val cacheManager = lazy { CacheManager(this) }
    val clipboardManager = lazy { ClipboardManager(this) }
    val editorInstance = lazy { EditorInstance(this) }
    val extensionManager = lazy { ExtensionManager(this) }
    val glideTypingManager = lazy { GlideTypingManager(this) }
    val keyboardManager = lazy { KeyboardManager(this) }
    val nlpManager = lazy { NlpManager(this) }
    val subtypeManager = lazy { SubtypeManager(this) }
    val themeManager = lazy { ThemeManager(this) }

    override fun onCreate() {
        super.onCreate()
        FlorisApplicationReference = WeakReference(this)
        try {
            Flog.install(
                context = this,
                isFloggingEnabled = BuildConfig.DEBUG,
                flogTopics = LogTopic.ALL,
                // Debug and info lines name keys, coordinates and looked-up words.
                flogLevels = Flog.LEVEL_ERROR or Flog.LEVEL_WARNING,
                flogOutputs = Flog.OUTPUT_CONSOLE,
            )
            CrashUtility.install(this)
            FlorisEmojiCompat.init(this)
            flogError { "dummy result: ${FlorisNative.isAvailable()}" }

            if (!UserManagerCompat.isUserUnlocked(this)) {
                cacheDir?.deleteContentsRecursively()
                extensionManager.value.init()
                registerReceiver(BootComplete(), IntentFilter(Intent.ACTION_USER_UNLOCKED))
                return
            }

            init()
        } catch (e: Exception) {
            CrashUtility.stageException(e)
            return
        }
    }

    fun init() {
        val tStart = SystemClock.elapsedRealtime()

        // 1. Initialize Datastore preferences immediately
        scope.launch(Dispatchers.IO) {
            // If the file cannot be read, everything not reached yet takes its
            // default, and the next change saves that over it. Keep what was there.
            val file = File(dataDir, "jetpref_datastore/${FlorisPreferenceModel.NAME}.jetpref")
            val saved = tryOrNull { file.takeIf { it.exists() }?.readBytes() }
            val result = FlorisPreferenceStore.initAndroid(
                context = this@FlorisApplication,
                datastoreName = FlorisPreferenceModel.NAME,
            )
            if (result.isFailure && saved != null) {
                Log.e("CrakeStartup", "saved settings could not be read", result.exceptionOrNull())
                tryOrNull { File(filesDir, "settings.unreadable").writeBytes(saved) }
            }
            preferenceStoreLoaded.value = true
        }

        // 2. Asynchronous background cache cleanup (never blocks UI thread). Skips the
        // theme-unzip staging dir "loaded", which block 5 writes into concurrently — the old
        // blanket wipe raced it and could delete a theme mid-load (re-unzip / unstyled flash).
        scope.launch(Dispatchers.IO) {
            try {
                cacheDir?.listFiles()?.forEach { f ->
                    if (f.name != "loaded") f.deleteRecursively()
                }
            } catch (_: Throwable) {}
        }

        // 3. Fast asynchronous extension, clipboard, and dictionary initialization
        scope.launch(Dispatchers.IO) {
            try {
                extensionManager.value.init()
                clipboardManager.value.initializeForContext(this@FlorisApplication)
                DictionaryManager.init(this@FlorisApplication)
                dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.init(this@FlorisApplication)
                dev.patrickgold.florisboard.ime.nlp.DiagnosticSyncManager.init(this@FlorisApplication)
                dev.patrickgold.florisboard.app.updater.UpdateManager.init(this@FlorisApplication)
            } catch (_: Throwable) {}
        }

        // 5. Pre-warm critical keyboard engines, layout cache, active theme, and dictionary blobs immediately in parallel
        scope.launch(Dispatchers.IO) {
            try {
                // Wait for the datastore (block 1) before reading pref-backed state below
                // (activeSubtype, active theme). Without this, block 5 raced block 1 and could
                // preload the DEFAULT subtype/theme, then redo the work when prefs landed.
                // Bounded: if prefs do not load within 3s, proceed anyway (prior behavior) so a
                // datastore stall can never hang the prewarm.
                withTimeoutOrNull(3000) { preferenceStoreLoaded.first { it } }
                val km = keyboardManager.value
                val tm = themeManager.value
                val nlp = nlpManager.value
                val sm = subtypeManager.value
                glideTypingManager.value
                // Pre-load layout and popup cache for active subtype
                km.layoutManager.preload(sm.activeSubtype)
                // Pre-warm active theme stylesheet parsing
                tm.updateActiveTheme()
                // Pre-load native CRKD dictionary and CRKB bigram blobs
                nlp.preloadProviders()
                // Warm native JNI symbol table and Rust engine cache.
                // (suggest is the public binding; the raw external it wraps
                // is private — the previous name here never compiled.)
                tryOrNull { FlorisNative.suggest("", 1) }
                // Locale path (e.g. en.txt) is used by EmojiSuggestionProvider; the emoji
                // PANEL loads "ime/media/emoji/root.txt", and the cache is keyed by path, so
                // warm that one too or the palette's first open is a guaranteed cache miss
                // (a 50-150ms main-thread parse). Both run here on the IO init dispatcher.
                EmojiData.get(this@FlorisApplication, FlorisLocale.default())
                EmojiData.get(this@FlorisApplication, "ime/media/emoji/root.txt")
            } catch (_: Throwable) {}
        }

        val tTotal = SystemClock.elapsedRealtime() - tStart
        Log.i("CrakeStartup", "Optimized cold-start main thread app init completed in ${tTotal}ms")
    }

    private inner class BootComplete : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            if (intent.action == Intent.ACTION_USER_UNLOCKED) {
                try {
                    unregisterReceiver(this)
                } catch (e: Exception) {
                    flogError { e.toString() }
                }
                mainHandler.post { init() }
            }
        }
    }
}

private tailrec fun Context.florisApplication(): FlorisApplication {
    return when (this) {
        is FlorisApplication -> this
        is ContextWrapper -> when {
            this.baseContext != null -> this.baseContext.florisApplication()
            else -> FlorisApplicationReference.get()!!
        }
        else -> tryOrNull { this.applicationContext as FlorisApplication } ?: FlorisApplicationReference.get()!!
    }
}

fun Context.appContext() = lazyOf(this.florisApplication())

fun Context.cacheManager() = this.florisApplication().cacheManager

fun Context.clipboardManager() = this.florisApplication().clipboardManager

fun Context.editorInstance() = this.florisApplication().editorInstance

fun Context.extensionManager() = this.florisApplication().extensionManager

fun Context.glideTypingManager() = this.florisApplication().glideTypingManager

fun Context.keyboardManager() = this.florisApplication().keyboardManager

fun Context.nlpManager() = this.florisApplication().nlpManager

fun Context.subtypeManager() = this.florisApplication().subtypeManager

fun Context.themeManager() = this.florisApplication().themeManager
