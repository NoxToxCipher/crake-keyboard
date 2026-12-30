/*
 * Copyright (C) 2022-2026 The FlorisBoard Contributors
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

package dev.patrickgold.florisboard.ime.nlp.latin

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.core.os.UserManagerCompat
import dev.patrickgold.florisboard.appContext
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.dictionary.FREQUENCY_MAX
import dev.patrickgold.florisboard.ime.dictionary.FREQUENCY_MIN
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.nlp.SpellingProvider
import dev.patrickgold.florisboard.ime.nlp.SpellingResult
import dev.patrickgold.florisboard.ime.nlp.MergedWordSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.SuggestionProvider
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.previousWord
import dev.patrickgold.florisboard.lib.devtools.flogDebug
import dev.patrickgold.florisboard.lib.devtools.flogInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.florisboard.lib.android.readText
import org.florisboard.lib.kotlin.guardedByLock
import org.florisboard.libnative.FlorisNative

class LatinLanguageProvider(context: Context) : SpellingProvider, SuggestionProvider {
    companion object {
        const val ProviderId = "org.florisboard.nlp.providers.latin"
        private const val RESTORE_RETRY_MS = 10_000L
    }

    private val appContext by context.appContext()
    private val wordData = guardedByLock { mutableMapOf<String, Int>() }
    private val wordDataSerializer = MapSerializer(String.serializer(), Int.serializer())

    /**
     * Whether a load attempt succeeded. The map's non-emptiness used to be
     * the guard, but the blob path keeps the map empty (the corpus lives
     * native-side), so it needs its own flag — without it every
     * ensureLoaded() re-ran the full blob load. Guarded by the wordData lock.
     */
    private var dictLoaded = false

    private val learnedLock = Any()
    private var learnedRestored = false
    private var nextRestoreAt = 0L

    override val providerId = ProviderId

    override val forcesSuggestionOn: Boolean
        get() = true

    override suspend fun create() {
        ensureLoaded()
    }

    override suspend fun destroy() {
    }

    private suspend fun ensureLoaded() = withContext(Dispatchers.IO) {
        wordData.withLock { words ->
            if (!dictLoaded) {
                dictLoaded = if (loadFromBlob(words)) {
                    true
                } else {
                    loadFromJson(words)
                    // JSON semantics unchanged: retry on next call only while
                    // the map stayed empty (i.e. the load failed).
                    words.isNotEmpty()
                }
            }
        }
        // After the dictionary: what was learned is weighed against it.
        restoreLearnedIfPossible()
    }

    /**
     * Restores what the user has taught this keyboard (learned words and
     * correction habits) once. Android may start it before the phone is
     * unlocked for the first time, when its files cannot be read yet. That
     * used to count as "nothing learned", and the next lesson was saved over
     * everything.
     *
     * @return whether it is safe to save.
     */
    private fun restoreLearnedIfPossible(): Boolean = synchronized(learnedLock) {
        if (learnedRestored) return true
        if (!FlorisNative.isAvailable() || !UserManagerCompat.isUserUnlocked(appContext)) return false
        // Asked for on every keystroke, so a failed try rests before the next.
        val now = SystemClock.elapsedRealtime()
        if (now < nextRestoreAt) return false
        val words = learnedStore.restore {
            FlorisNative.importLearned(it).also { n -> Log.i("CrakeStartup", "learned state restored: $n words") }
        }
        val offsets = offsetsStore.restore {
            FlorisNative.importTouchOffsets(it).also { n -> Log.i("CrakeStartup", "touch offsets restored: $n keys") }
        }
        nativeSuggestCache.evictAll()
        learnedRestored = words && offsets
        if (!learnedRestored) {
            Log.w("CrakeStartup", "learned state not readable yet (words=$words, touch=$offsets)")
            nextRestoreAt = now + RESTORE_RETRY_MS
        }
        return learnedRestored
    }

    /**
     * Fast path: the CRKD binary blob (built by utils/gen_dict_blob.py). The
     * native trie fills from ONE JNI call; the corpus lives native-side only
     * (the Kotlin glide classifier that used to mirror it is gone).
     * Returns false on any failure so the JSON path takes over —
     * partial native inserts before a failure are harmless, inserts are
     * idempotent and the JSON path re-covers them.
     */
    private fun loadFromBlob(words: MutableMap<String, Int>): Boolean {
        if (!FlorisNative.isAvailable()) return false
        return try {
            val tStart = SystemClock.elapsedRealtime()
            val bytes = appContext.assets.open("ime/dict/data.crkd").use { it.readBytes() }
            val tRead = SystemClock.elapsedRealtime()
            val nativeCount = FlorisNative.loadDictionaryBlob(bytes)
            if (nativeCount < 0) return false
            val tNative = SystemClock.elapsedRealtime()
            // No JVM mirror of the dictionary any more: the corpus lives
            // native-side only. The map stays empty on this path — it only
            // fills on JSON fallback.
            Log.i(
                "CrakeStartup",
                "dict load (blob): assetRead=${tRead - tStart}ms nativeLoad(1 JNI call)=${tNative - tRead}ms " +
                    "total=${tNative - tStart}ms words=$nativeCount",
            )
            flogInfo { "Loaded $nativeCount dictionary words from CRKD blob" }
            // Bigram LM rides the same load: ids in the CRKB table index the
            // dictionary blob's entry order, so it must load after the
            // dictionary. Optional — on any failure suggestions simply run
            // without context re-ranking.
            try {
                val bgBytes = appContext.assets.open("ime/dict/bigrams.crkb").use { it.readBytes() }
                val tBigram = SystemClock.elapsedRealtime()
                val pairs = FlorisNative.loadBigramBlob(bgBytes)
                Log.i(
                    "CrakeStartup",
                    "bigram load: read+parse=${SystemClock.elapsedRealtime() - tNative}ms " +
                        "(native=${SystemClock.elapsedRealtime() - tBigram}ms) pairs=$pairs",
                )
            } catch (e: Exception) {
                flogDebug { "CRKB bigram load failed (context re-ranking off): ${e.message}" }
            }
            true
        } catch (e: Exception) {
            words.clear()
            flogDebug { "CRKD blob load failed, falling back to JSON: ${e.message}" }
            false
        }
    }

    private fun loadFromJson(words: MutableMap<String, Int>) {
        try {
            val tStart = SystemClock.elapsedRealtime()
            val rawData = appContext.assets.readText("ime/dict/data.json")
            val tRead = SystemClock.elapsedRealtime()
            val jsonData = Json.decodeFromString(wordDataSerializer, rawData)
            val tParse = SystemClock.elapsedRealtime()
            words.putAll(jsonData)
            val tMap = SystemClock.elapsedRealtime()

            // Populate native Rust Trie with dictionary words
            for ((word, freq) in jsonData) {
                FlorisNative.insertWord(word, freq)
            }
            val tInsert = SystemClock.elapsedRealtime()
            Log.i(
                "CrakeStartup",
                "dict load: assetRead=${tRead - tStart}ms jsonParse=${tParse - tRead}ms " +
                    "kotlinMap=${tMap - tParse}ms nativeInsert(${jsonData.size} JNI calls)=${tInsert - tMap}ms " +
                    "total=${tInsert - tStart}ms",
            )
            flogInfo { "Loaded ${jsonData.size} dictionary words into native Rust Trie" }
        } catch (e: Exception) {
            flogDebug { "Error loading dictionary: ${e.message}" }
        }
    }

    override suspend fun preload(subtype: Subtype) {
        ensureLoaded()
    }

    override suspend fun spell(
        subtype: Subtype,
        word: String,
        precedingWords: List<String>,
        followingWords: List<String>,
        maxSuggestionCount: Int,
        allowPossiblyOffensive: Boolean,
        isPrivateSession: Boolean,
    ): SpellingResult {
        if (word.isBlank()) return SpellingResult.unspecified()
        ensureLoaded()
        // Nearest preceding word (when the spell checker provides sentence
        // context) lets the bigram re-ranker order replacements sensibly.
        val prev = precedingWords.firstOrNull().orEmpty()
        val suggestions = FlorisNative.suggest(word, maxSuggestionCount, prev)
        val wordList = suggestions.map { it.text }
        return if (wordList.any { it.equals(word, ignoreCase = true) }) {
            SpellingResult.validWord()
        } else if (wordList.isNotEmpty()) {
            SpellingResult.typo(wordList.toTypedArray())
        } else {
            SpellingResult.unspecified()
        }
    }

    override suspend fun suggest(
        subtype: Subtype,
        content: EditorContent,
        maxCandidateCount: Int,
        allowPossiblyOffensive: Boolean,
        isPrivateSession: Boolean,
    ): List<SuggestionCandidate> {
        ensureLoaded()
        val query = when {
            content.textBeforeSelection.isNotEmpty() -> content.textBeforeSelection.takeLastWhile { !it.isWhitespace() }
            content.composingText.isNotBlank() -> content.composingText
            else -> content.currentWordText
        }.trim()

        if (query.isBlank()) {
            // Nothing being composed: offer NEXT-WORD predictions for the
            // word just committed (personal pairs outrank the shipped LM).
            // Plain suggestions only — nothing here may auto-commit.
            val prevCommitted = previousWord(content.textBeforeSelection)
            if (!FlorisNative.isAvailable()) return emptyList()
            // A blank prev is a sentence start: the native side answers
            // with capitalized starters instead of going silent.
            // Private sessions predict from the shipped model only: what
            // this keyboard has learned about its user stays off the
            // screen the user marked private.
            return FlorisNative.predictNextWords(
                prevCommitted,
                3,
                includePersonal = !isPrivateSession,
            ).map { word ->
                WordSuggestionCandidate(
                    text = word,
                    confidence = 0.5,
                    isEligibleForAutoCommit = false,
                    sourceProvider = this,
                    contextWord = prevCommitted,
                )
            }
        }

        // Zero-allocation backward token scan for merge repairs ("shou kd" -> "should", "cha nbn ges" -> "changes")
        val fullText = content.textBeforeSelection
        val searchEnd = (fullText.length - query.length).coerceAtLeast(0)
        val (prevStart, prevEnd) = findTokenBackwards(fullText, searchEnd)
        // The line above is another sentence, not context for this one.
        val prevToken = if (prevStart < prevEnd && fullText.substring(prevEnd, searchEnd).none { it == '\n' }) {
            fullText.substring(prevStart, prevEnd)
        } else {
            ""
        }

        val (precStart, precEnd) = if (prevStart > 0) findTokenBackwards(fullText, prevStart) else 0 to 0
        val precedingToken = if (precStart < precEnd) fullText.substring(precStart, precEnd) else ""
        lastPrevToken = prevToken

        return buildList {
            // 0. Spurious mid-word space repair: offered first, never
            // auto-committed — the user taps it deliberately and BOTH
            // fragments are replaced (see MergedWordSuggestionCandidate).
            if (FlorisNative.isAvailable() && prevToken.isNotEmpty()) {
                // The engine answers in small letters: "Cha ged" is "Changed". A lone "I"
                // is a capital by itself, except where a sentence starts ("I nstead").
                fun recase(merged: String, first: String, firstStart: Int): String {
                    val keeps = first[0].isUpperCase() &&
                        (first != "I" || isSentenceStart(fullText, fullText.substring(firstStart)))
                    return if (keeps) merged.replaceFirstChar { it.uppercase() } else merged
                }
                val merged = FlorisNative.mergeRepair(prevToken, query, precedingToken)
                if (merged != null) {
                    add(
                        MergedWordSuggestionCandidate(
                            text = recase(merged, prevToken, prevStart),
                            secondaryText = "$prevToken $query",
                            confidence = 0.9,
                            sourceProvider = this@LatinLanguageProvider,
                        )
                    )
                } else if (precedingToken.isNotEmpty()) {
                    // Three-fragment repair ("cha nbn ges"): witness is one
                    // more token back.
                    val (witStart, witEnd) = if (precStart > 0) findTokenBackwards(fullText, precStart) else 0 to 0
                    val witness = if (witStart < witEnd) fullText.substring(witStart, witEnd) else ""
                    val merged3 = FlorisNative.mergeRepair3(precedingToken, prevToken, query, witness)
                    if (merged3 != null) {
                        add(
                            MergedWordSuggestionCandidate(
                                text = recase(merged3, precedingToken, precStart),
                                secondaryText = "$precedingToken $prevToken $query",
                                confidence = 0.9,
                                sourceProvider = this@LatinLanguageProvider,
                                fragments = 3,
                            )
                        )
                    }
                }
            }

            // 1. Check Smart Text Expansion & User Snippets First
            try {
                val snippetCandidates = DictionaryManager.default().queryUserDictionary(query, subtype.primaryLocale)
                addAll(snippetCandidates)
            } catch (e: Exception) {
                // Ignore
            }

            // 1b. Personal-dictionary words into the native trie, now that
            // step 1 has warmed the dictionary cache (finding 24).
            syncUserVocabulary()

            // 2. Fleet Telemetry Fast Typo Corrections
            val cleanWordQuery = sanitizeWordToken(query, trimTrailingWhitespace = false)
            if (cleanWordQuery.isNotBlank()) {
                // Hunt 2026-09-18 (findings 17, 25): the engine judges only
                // this trailing letter/apostrophe run, so that run - as
                // typed, before apostrophe normalisation - is what every
                // word candidate below replaces and is stamped with.
                val typedSpan = query.takeLast(cleanWordQuery.length)
                val fleetCorrection = FLEET_TYPO_CORRECTIONS[cleanWordQuery.fastLowercase()]
                // Hunt 2026-09-18 (finding 19): the map fired ahead of the
                // engine with no off-switch, so a real word on its left side
                // was rewritten ("no ifs" -> "no it's") and the backspace
                // revert that teaches the engine never reached it. A token
                // the trie knows - shipped, learned from a revert, or in the
                // personal dictionary - is exact to the engine, and
                // autocorrect never touches an exact word; the map yields
                // the same way, in private sessions too (the engine's
                // exact-word test does not depend on includePersonal).
                if (fleetCorrection != null && !isKnownToEngine(cleanWordQuery)) {
                    val formatted = when {
                        cleanWordQuery.all { it.isUpperCase() } -> fleetCorrection.uppercase()
                        cleanWordQuery.first().isUpperCase() -> fleetCorrection.replaceFirstChar { it.uppercase() }
                        else -> fleetCorrection
                    }
                    add(
                        WordSuggestionCandidate(
                            text = formatted,
                            secondaryText = "Correction",
                            confidence = 1.0,
                            isEligibleForAutoCommit = true,
                            sourceProvider = this@LatinLanguageProvider,
                            replacesText = typedSpan,
                        )
                    )
                }

                // 3. Native Safe Rust Trie Word Predictions with High-Speed LRU Cache
                if (FlorisNative.isAvailable()) {
                    // Private sessions get the shipped model only: the
                    // user's own learned corrections stay off that screen.
                    val includePersonal = !isPrivateSession
                    val fetch = { q: String ->
                        val cacheKey = SuggestionCacheKey(q, maxCandidateCount, prevToken, includePersonal)
                        nativeSuggestCache.get(cacheKey) ?: run {
                            val fetched = FlorisNative.suggest(q, maxCandidateCount, prevToken, includePersonal)
                            nativeSuggestCache.put(cacheKey, fetched)
                            fetched
                        }
                    }
                    var candidates = fetch(cleanWordQuery)
                    // Sentence-start auto-shift (phone check 2026-09-18):
                    // "Lile" as the first word of a message carries the
                    // keyboard's capital, not the person's, and a
                    // capitalised token is otherwise a name the engine never
                    // corrects — so the first word of every message went
                    // uncorrected. When the capital is the sentence start's
                    // and the engine offers no fix for the token as typed,
                    // ask again with the lowercase token and give the answer
                    // its capital back. Mid-sentence capitals stay names.
                    var recased = false
                    val autoCapped = cleanWordQuery.length >= 2 &&
                        cleanWordQuery[0].isUpperCase() &&
                        cleanWordQuery.drop(1).none { it.isUpperCase() } &&
                        isSentenceStart(fullText, query)
                    if (autoCapped && candidates.none { it.isAutocorrect }) {
                        val again = fetch(cleanWordQuery.replaceFirstChar { it.lowercase() })
                        if (again.any { it.isAutocorrect }) {
                            candidates = again
                            recased = true
                        }
                    }
                    for ((index, candidate) in candidates.withIndex()) {
                        val shown = if (recased) candidate.text.replaceFirstChar { it.uppercase() } else candidate.text
                        // Avoid duplicates if snippet or fleet correction already added
                        if (none { it.text.toString().equals(shown, ignoreCase = true) }) {
                            add(
                                WordSuggestionCandidate(
                                    text = shown,
                                    secondaryText = null,
                                    confidence = 0.9 - (index * 0.1),
                                    isEligibleForAutoCommit = candidate.isAutocorrect,
                                    sourceProvider = this@LatinLanguageProvider,
                                    replacesText = typedSpan,
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Whether [token] (the trailing run of [textBefore]) starts a sentence:
     * nothing before it, or sentence punctuation / a line break before the
     * whitespace. That is exactly where the keyboard's auto-shift supplies a
     * capital the person did not type.
     */
    private fun isSentenceStart(textBefore: CharSequence, token: String): Boolean {
        val before = textBefore.subSequence(0, (textBefore.length - token.length).coerceAtLeast(0))
            .trimEnd { it == ' ' || it == '\t' }
        if (before.isEmpty()) return true
        val last = before.last()
        return last == '.' || last == '!' || last == '?' || last == '\n'
    }

    private fun String.fastLowercase(): String {
        for (i in 0 until length) {
            val c = this[i]
            if (c in 'A'..'Z') {
                return this.lowercase()
            }
        }
        return this
    }

    /** Would the engine leave this token alone? False when native is absent,
     *  so the fleet map keeps working as the only corrector in that state. */
    private fun isKnownToEngine(word: String): Boolean {
        return FlorisNative.isAvailable() && FlorisNative.isKnownWord(word)
    }

    /** Personal-dictionary generation last mirrored into the native trie. */
    @Volatile private var syncedVocabularyGeneration = -1

    /**
     * Mirrors the personal dictionaries (Floris + system) into the native
     * trie whenever they change. Hunt 2026-09-18 (finding 24): adding "vs"
     * or "ghosted" in Settings > Dictionary changed nothing, because both
     * dictionary caches index shortcut hits only and no code pushed plain
     * words native-side, so "me vs you" kept committing "me s you". A word
     * in the trie is exact to the engine, and autocorrect never touches an
     * exact word (the fleet gate above honours it too). Runs on the suggest
     * path after ensureLoaded(), so the mirror lands on top of the shipped
     * corpus; goes through insertWord so the secret inspector and the
     * never-demote frequency contract apply; and evicts the suggest cache,
     * whose entries were computed before the words existed.
     */
    private fun syncUserVocabulary() {
        if (!FlorisNative.isAvailable()) return
        val dictionaryManager = try {
            DictionaryManager.default()
        } catch (e: Exception) {
            return
        }
        val generation = dictionaryManager.vocabularyGeneration
        if (generation == syncedVocabularyGeneration) return
        syncedVocabularyGeneration = generation
        var pushed = 0
        for ((word, freq) in dictionaryManager.vocabularyWords()) {
            val token = word.trim()
            // A multi-word entry is a snippet body, not vocabulary.
            if (token.isEmpty() || token.any { it.isWhitespace() }) continue
            FlorisNative.insertWord(token, freq.coerceIn(FREQUENCY_MIN, FREQUENCY_MAX))
            pushed++
        }
        if (pushed > 0) {
            nativeSuggestCache.evictAll()
        }
    }

    private data class SuggestionCacheKey(
        val query: String,
        val maxCount: Int,
        val prevToken: String,
        val includePersonal: Boolean = true,
    )

    private val nativeSuggestCache = object : android.util.LruCache<SuggestionCacheKey, List<org.florisboard.libnative.FlorisNative.NativeCandidate>>(128) {}

    private val LATIN_SPACING_EXPANDED_WORDS = setOf(
        "all", "at", "but", "by", "for", "from", "in", "into", "of", "on", "or",
        "the", "to", "with",
    )

    private val FLEET_TYPO_CORRECTIONS = FleetTypoCorrections.MAP

    /** Prev token captured during the most recent suggest() call, so an
     *  acceptance can record the personal bigram (prev, accepted). */
    @Volatile private var lastPrevToken: String = ""

    override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) {
        // Never log candidate content: on debug builds flogDebug writes to
        // logcat, and typed words must not leave the app even there.
        flogDebug { "suggestion accepted (${candidate.javaClass.simpleName})" }
        if (candidate is WordSuggestionCandidate) {
            val acceptedWord = candidate.text.toString()
            FlorisNative.insertWord(acceptedWord, 100)
            // Personal context: the user wrote acceptedWord after this one.
            // Incognito never reaches this path. A predicted next word knows
            // what it was predicted from; lastPrevToken still belongs to the
            // word typed before it and is one word too far back.
            val prev = candidate.contextWord ?: lastPrevToken
            if (prev.any { it.isLetter() }) {
                FlorisNative.recordPersonalBigram(prev, acceptedWord)
            }
            persistLearnedState()
        }
    }

    /**
     * Writes the learned state to app-private storage so it survives
     * restarts. Called after learn events (rare, tap-driven); the blob is
     * KB-scale, capped in the native layer. Incognito sessions never reach
     * this path — acceptance callbacks are gated upstream.
     */
    private val learnedStore by lazy { LearnedStateStore(appContext.filesDir, "crake_learned.crkl") }
    private val offsetsStore by lazy { LearnedStateStore(appContext.filesDir, "crake_touch.crkt") }

    // One at a time: a tap can teach a word and a correction together, and two
    // saves writing the same file would leave one that cannot be read back.
    @Synchronized
    private fun persistLearnedState() {
        // Every learning mutation funnels through here, so this is also
        // where the suggestion cache dies: cached results embed learned
        // words, personal bigrams, and rejected corrections, and serving
        // them stale would resurrect autocorrects the user just rejected.
        nativeSuggestCache.evictAll()
        if (!restoreLearnedIfPossible()) return
        try {
            val data = FlorisNative.exportLearned() ?: return
            learnedStore.save(data)
            FlorisNative.exportTouchOffsets()?.let { offsetsStore.save(it) }
        } catch (e: Exception) {
            flogDebug { "learned state persist failed: ${e.message}" }
        }
    }

    override suspend fun notifyWordCorrected(subtype: Subtype, typed: String, meant: String) {
        if (!FlorisNative.isAvailable()) return
        FlorisNative.recordPersonalCorrection(typed, meant)
        // Saved at once, and past the suggestion cache: it used to wait for
        // some later tap, so a lesson took effect at a moment that had nothing
        // to do with it, or was lost with the process.
        persistLearnedState()
    }

    override suspend fun notifyCommitReverted(
        subtype: Subtype,
        originalText: String,
        candidate: SuggestionCandidate,
    ) {
        // The second refusal of the same correction retires it, and only
        // then is the word they keep typing taken into the dictionary:
        // backspace after a CORRECT fix, followed by a space, looks just the
        // same and must not teach the keyboard "teh".
        if (FlorisNative.recordRejectedCorrection(originalText, candidate.text.toString())) {
            FlorisNative.insertWord(originalText, 100)
        }
        persistLearnedState()
    }

    /** Only a word this keyboard learned from its user can be unlearned. */
    override fun canRemoveSuggestion(candidate: SuggestionCandidate): Boolean =
        candidate is WordSuggestionCandidate &&
            FlorisNative.isLearnedWord(candidate.text.toString()) &&
            !DictionaryManager.default().isSystemWord(candidate.text.toString())

    override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
        flogDebug { "suggestion removal requested (${candidate.javaClass.simpleName})" }
        if (!canRemoveSuggestion(candidate)) return false
        val word = candidate.text.toString()
        // The personal dictionary first: it is copied into the engine again
        // whenever it changes, and would bring the word straight back.
        DictionaryManager.default().deleteWord(word)
        syncUserVocabulary()
        FlorisNative.forgetWord(word)
        persistLearnedState()
        return true
    }

    private fun findTokenBackwards(text: CharSequence, endIndex: Int): Pair<Int, Int> {
        var end = endIndex
        while (end > 0 && text[end - 1].isWhitespace()) {
            end--
        }
        var start = end
        while (start > 0 && !text[start - 1].isWhitespace()) {
            start--
        }
        return start to end
    }

    private fun sanitizeWordToken(text: CharSequence, trimTrailingWhitespace: Boolean = false): String {
        if (text.isEmpty()) return ""
        var end = text.length
        if (trimTrailingWhitespace) {
            while (end > 0 && text[end - 1].isWhitespace()) {
                end--
            }
        }
        if (end == 0) return ""
        var start = end - 1
        var hasTypographicApostrophe = false
        while (start >= 0) {
            val c = text[start]
            if (c.isLetter() || c == '\'') {
                start--
            } else if (c == '’' || c == '‘' || c == '´' || c == '`') {
                hasTypographicApostrophe = true
                start--
            } else {
                break
            }
        }
        start++
        if (start >= end) return ""
        if (!hasTypographicApostrophe) {
            if (start == 0 && end == text.length && text is String) {
                return text
            }
            return text.subSequence(start, end).toString()
        }
        val sb = java.lang.StringBuilder(end - start)
        for (i in start until end) {
            val c = text[i]
            when (c) {
                '’', '‘', '´', '`' -> sb.append('\'')
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

}
