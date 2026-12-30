/*
 * Copyright (C) 2025-2026 The FlorisBoard Contributors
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

package org.florisboard.libnative

/**
 * JNI interface to native crake-core NLP engine, crake-privacy Secret Shield, and Boreal YARA scanner.
 */
object FlorisNative {
    private var isLoaded = false

    init {
        try {
            System.loadLibrary("fl_native")
            isLoaded = true
        } catch (_: UnsatisfiedLinkError) {
            isLoaded = false
        }
    }

    data class ShieldInspectionResult(
        val isSecretDetected: Boolean,
        val warningMessage: String?,
        val redactedText: String,
    )

    data class ThreatResult(
        val ruleName: String,
        val category: String,
        val severity: String,
    )

    data class MetaScrubResult(
        val invisibleCharsRemoved: Int,
        val urlsSanitized: Boolean,
        val cleanedText: String,
    )

    data class NativeCandidate(
        val text: String,
        val isAutocorrect: Boolean,
    )

    data class ClipboardIncoming(
        val cleanedText: String,
        val isSensitive: Boolean,
    )

    fun isAvailable(): Boolean = isLoaded

    /**
     * Bulk-loads the shipped CRKD dictionary blob into the native trie in a
     * single JNI call. Returns the number of words loaded, or -1 if the blob
     * is rejected — callers must then fall back to the JSON path.
     */
    fun loadDictionaryBlob(data: ByteArray): Int {
        if (!isLoaded || data.isEmpty()) return -1
        return nativeNlpLoadDictBlob(data)
    }

    /**
     * Uploads a keyboard layout's touch bounds (flat [l,t,r,b] per key) for
     * shadow hit-testing. Returns the layout generation, or -1 on failure.
     */
    fun hitSetKeys(rects: FloatArray, chars: String = ""): Int {
        if (!isLoaded || rects.isEmpty()) return -1
        return nativeHitSetKeys(rects, chars)
    }

    /** Learned per-key touch offsets (CRKT blob) for persistence. */
    fun exportTouchOffsets(): ByteArray? {
        if (!isLoaded) return null
        return nativeHitExportOffsets().takeIf { it.size > 9 }
    }

    /** Restores per-key touch offsets; entries restored, or -1 on rejection. */
    /** Restores per-key touch offsets; entries restored, or -1 on rejection. */
    fun importTouchOffsets(data: ByteArray): Int {
        if (!isLoaded || data.isEmpty()) return -1
        return nativeHitImportOffsets(data)
    }

    /** Records a physical biometric touch hit with contact ellipse and orientation angle correction. */
    fun recordTouchHit(char: Char, x: Float, y: Float, major: Float = 0f, minor: Float = 0f, orientation: Float = 0f) {
        if (!isLoaded) return
        nativeRecordTouchHit(char.code, x, y, major, minor, orientation)
    }

    /** Returns the learned centroid offset (dx, dy) for a character. */
    fun getTouchOffset(char: Char): Pair<Float, Float> {
        if (!isLoaded) return Pair(0f, 0f)
        val arr = nativeGetTouchOffset(char.code)
        return if (arr.size >= 2) Pair(arr[0], arr[1]) else Pair(0f, 0f)
    }

    /**
     * Batched full-precision offsets for [codes]: one JNI crossing returns a
     * flat `[dx0, dy0, dx1, dy1, ...]` array whose i-th pair equals
     * [getTouchOffset] for `codes[i]`. Used per tap by the adaptive hit test to
     * replace ~30 single-char crossings with one. Returns an all-zero array of
     * the right length when the library is not loaded, so callers can index it
     * unconditionally.
     */
    fun getTouchOffsets(codes: IntArray): FloatArray {
        if (!isLoaded || codes.isEmpty()) return FloatArray(codes.size * 2)
        val arr = nativeGetTouchOffsets(codes)
        return if (arr.size == codes.size * 2) arr else FloatArray(codes.size * 2)
    }

    /** Returns all learned per-key offsets for DevTools telemetry visualization. */
    fun getAllTouchOffsets(): List<Pair<Char, Pair<Float, Float>>> {
        if (!isLoaded) return emptyList()
        val raw = nativeGetAllTouchOffsets() ?: return emptyList()
        return raw.mapNotNull { str ->
            val colon = str.indexOf(':')
            val comma = str.indexOf(',')
            if (colon > 0 && comma > colon) {
                val ch = str[0]
                val dx = str.substring(colon + 1, comma).toFloatOrNull() ?: 0f
                val dy = str.substring(comma + 1).toFloatOrNull() ?: 0f
                Pair(ch, Pair(dx, dy))
            } else null
        }
    }

    /**
     * Shadow hit test against the uploaded layout: key index, -1 for no key,
     * -2 when [generation] is no longer the current layout (skip, don't count).
     */
    fun hitTest(generation: Int, x: Float, y: Float): Int {
        if (!isLoaded) return -2
        return nativeHitTest(generation, x, y)
    }

    /**
     * Two-token spurious-space repair: returns the dictionary word the two
     * fragments were meant to be ("shou" + "kd" -> "should"), or null when
     * they should not merge. Legitimate word pairs never merge.
     */
    fun mergeRepair(prevWord: String, current: String, preceding: String = ""): String? {
        if (!isLoaded || prevWord.isEmpty() || current.isEmpty()) return null
        return nativeNlpMergeRepair(preceding, prevWord, current).takeIf { it.isNotEmpty() }
    }

    /** Records that the user wrote [nextWord] after [prevWord] (personal context). */
    fun recordPersonalBigram(prevWord: String, nextWord: String) {
        invalidateLetterPredictionMemo()
        if (!isLoaded || prevWord.isEmpty() || nextWord.isEmpty()) return
        nativeNlpRecordPersonalBigram(prevWord, nextWord)
    }

    /** Learned state (user words + correction habits) as a CRKL blob. */
    fun exportLearned(): ByteArray? {
        if (!isLoaded) return null
        return nativeNlpExportLearned().takeIf { it.isNotEmpty() }
    }

    /** Restores a CRKL blob; returns learned-word count or -1 on rejection. */
    fun importLearned(data: ByteArray): Int {
        invalidateLetterPredictionMemo()
        if (!isLoaded || data.isEmpty()) return -1
        return nativeNlpImportLearned(data)
    }

    /**
     * Three-fragment split repair ("cha" + "nbn" + "ges" -> "changes"), or
     * null. Fuzzy joins fire only under a unique context witness from
     * [preceding]; exact joins may fire witness-free.
     */
    fun mergeRepair3(first: String, second: String, third: String, preceding: String = ""): String? {
        if (!isLoaded || first.isEmpty() || second.isEmpty() || third.isEmpty()) return null
        return nativeNlpMergeRepair3(preceding, first, second, third).takeIf { it.isNotEmpty() }
    }

    fun insertWord(word: String, frequency: Int) {
        invalidateLetterPredictionMemo()
        if (!isLoaded) return
        // Never learn text if it is detected as a secret/mnemonic or threat
        val inspection = inspectSecret(word)
        if (inspection.isSecretDetected) return

        nativeNlpInsertWord(word, frequency)
    }

    /**
     * True when the native trie knows [word] (shipped corpus, or learned
     * from a revert, an accepted suggestion or the personal dictionary),
     * matched as the engine's own exact-word test matches it. A known word
     * is one the engine would never autocorrect, so callers holding their
     * own correction tables (the fleet map) must yield too.
     */
    /**
     * The word [prev] should have been, now that [next] has been typed after
     * it, or null when the following word settles nothing. "its" and "it's"
     * are the case this exists for: nothing at the moment of typing can tell
     * them apart, and the word after decides.
     */
    fun retroWordFix(prev: String, next: String): String? {
        if (!isLoaded || prev.isBlank() || next.isBlank()) return null
        return nativeNlpRetroWordFix(prev, next).takeIf { it.isNotEmpty() }
    }

    /** True when the user taught this word, so [forgetWord] has something to do. */
    fun isLearnedWord(word: String): Boolean {
        if (!isLoaded || word.isBlank()) return false
        return nativeNlpIsLearnedWord(word)
    }

    /** Unlearns [word], its pairs and every correction leading to or from it. */
    fun forgetWord(word: String) {
        if (!isLoaded || word.isBlank()) return
        invalidateLetterPredictionMemo()
        nativeNlpForgetWord(word)
    }

    fun isKnownWord(word: String): Boolean {
        if (!isLoaded || word.isBlank()) return false
        return nativeNlpIsKnownWord(word)
    }

    /**
     * Loads the CRKB bigram language model used for context re-ranking.
     * Returns the pair count, or -1 on rejection (suggestions then simply
     * run without context re-ranking — no fallback needed).
     */
    fun loadBigramBlob(data: ByteArray): Int {
        if (!isLoaded || data.isEmpty()) return -1
        return nativeNlpLoadBigramBlob(data)
    }

    /**
     * @param includePersonal false in a private/incognito session: the
     *   user's own learned corrections stay off that screen, as next-word
     *   prediction already promises.
     */
    fun suggest(query: String, limit: Int = 3, prevWord: String = "", includePersonal: Boolean = true): List<NativeCandidate> {
        if (!isLoaded || query.isBlank()) return emptyList()
        val rawMatches = nativeNlpSuggestCtx(query, prevWord, limit, includePersonal)
        return rawMatches.map { raw ->
            val lastColon = raw.lastIndexOf(':')
            if (lastColon > 0) {
                val word = raw.substring(0, lastColon)
                val isAuto = raw.substring(lastColon + 1) == "1"
                NativeCandidate(word, isAuto)
            } else {
                NativeCandidate(raw, false)
            }
        }
    }

    /** Words most likely to FOLLOW prevWord (personal pairs first, then the
     * shipped language model) — the next-word suggestion row. */
    fun predictNextWords(
        prevWord: String,
        maxResults: Int = 3,
        includePersonal: Boolean = true,
    ): List<String> {
        if (!isLoaded) return emptyList()
        // Blank prev is valid: the native side answers sentence starters.
        return nativeNlpPredictNextWords(prevWord, maxResults, includePersonal).toList()
    }

    @JvmStatic
    private external fun nativeNlpPredictNextWords(
        prevWord: String,
        maxResults: Int,
        includePersonal: Boolean,
    ): Array<String>

    /** Single-entry memo for letter predictions: the tap-down handler, the
     * flick preview and the Compose bar all ask for the SAME (prefix, prev)
     * state between keystrokes, and the down-handler sits on the touch
     * path. Invalidated whenever learning mutates the model. */
    @Volatile private var letterPredictionMemo: Triple<String, String, Map<Char, String>>? = null

    internal fun invalidateLetterPredictionMemo() {
        letterPredictionMemo = null
    }

    /**
     * Memo-only variant for latency-critical callers (the touch-down
     * handler): returns the cached predictions when they match the given
     * state, or null WITHOUT crossing JNI. Callers fall back to their
     * non-predictive path on null; a background warmer keeps the memo
     * fresh between keystrokes.
     */
    fun predictNextLetterWordsCached(prefix: String, prevWord: String): Map<Char, String>? {
        if (!isLoaded) return null
        letterPredictionMemo?.let { (p, pw, cached) ->
            if (p == prefix && pw == prevWord) return cached
        }
        return null
    }

    fun predictNextLetterWords(prefix: String = "", prevWord: String = ""): Map<Char, String> {
        if (!isLoaded) return emptyMap()
        letterPredictionMemo?.let { (p, pw, cached) ->
            if (p == prefix && pw == prevWord) return cached
        }
        val rawMatches = nativeNlpPredictNextLetterWords(prefix, prevWord)
        val result = mutableMapOf<Char, String>()
        for (raw in rawMatches) {
            val colonIdx = raw.indexOf(':')
            if (colonIdx > 0 && raw.isNotEmpty()) {
                val ch = raw[0].lowercaseChar()
                val word = raw.substring(colonIdx + 1)
                result[ch] = word
            }
        }
        letterPredictionMemo = Triple(prefix, prevWord, result)
        return result
    }

    /**
     * Runs a stateless composer ("hangul-unicode" or "kana-unicode") over
     * [preceding] + [toInsert]. Returns the (utf16UnitsToDelete, replacement)
     * action, or null when the native lib is unavailable or has no action —
     * callers fall back to plain appending.
     */
    fun composerAction(kind: String, preceding: String, toInsert: String): Pair<Int, String>? {
        if (!isLoaded) return null
        // A lone surrogate in toInsert (impossible from real key events) has
        // no composer action; unpaired surrogates in preceding (takeLast can
        // split an astral char at the window edge) are replaced per-unit so
        // the valid tail still composes.
        if (hasUnpairedSurrogate(toInsert)) return null
        val raw = nativeComposerAction(kind, sanitizeUtf16(preceding), toInsert) ?: return null
        return decodeComposerAction(raw)
    }

    /**
     * Registers a "with-rules" composer rule table. Entries must be passed in
     * their original (JSON) order: key U+001F value, joined by U+001E.
     * Returns a handle for [composerActionRules], or -1 when the native lib
     * is unavailable or the blob is malformed.
     */
    fun composerRegisterRules(rulesBlob: String): Long {
        if (!isLoaded) return -1L
        return nativeComposerRegisterRules(rulesBlob)
    }

    fun composerActionRules(handle: Long, preceding: String, toInsert: String): Pair<Int, String>? {
        if (!isLoaded || handle < 0L) return null
        if (hasUnpairedSurrogate(toInsert)) return null
        val raw = nativeComposerActionRules(handle, sanitizeUtf16(preceding), toInsert) ?: return null
        return decodeComposerAction(raw)
    }

    private fun hasUnpairedSurrogate(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> i += 2
                c.isSurrogate() -> return true
                else -> i++
            }
        }
        return false
    }

    /** Replaces each unpaired surrogate with U+FFFD (String::from_utf16_lossy semantics). */
    private fun sanitizeUtf16(s: String): String {
        if (!hasUnpairedSurrogate(s)) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> {
                    sb.append(c).append(s[i + 1])
                    i += 2
                }
                c.isSurrogate() -> {
                    sb.append('\uFFFD')
                    i++
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun decodeComposerAction(raw: String): Pair<Int, String>? {
        // The replacement is the last field of a limit-2 split, so pipes
        // inside composed text survive.
        val parts = raw.split("|", limit = 2)
        val n = parts.getOrNull(0)?.toIntOrNull() ?: return null
        return n to (parts.getOrNull(1) ?: "")
    }

    fun sanitizeUrl(rawUrl: String): String {
        if (!isLoaded || rawUrl.isBlank()) return rawUrl
        return nativeSanitizeUrl(rawUrl)
    }

    fun sanitizeText(rawText: String): String {
        if (!isLoaded || rawText.isBlank()) return rawText
        return nativeSanitizeText(rawText)
    }

    fun inspectSecret(rawText: String): ShieldInspectionResult {
        if (!isLoaded || rawText.isBlank()) {
            return ShieldInspectionResult(false, null, rawText)
        }
        val raw = nativeInspectSecret(rawText)
        val parts = raw.split("|", limit = 3)
        val isDetected = parts.getOrNull(0) == "1"
        val warning = parts.getOrNull(1)?.takeIf { it.isNotEmpty() }
        val redacted = parts.getOrNull(2) ?: rawText
        return ShieldInspectionResult(isDetected, warning, redacted)
    }

    fun metascrubText(rawText: String): MetaScrubResult {
        if (!isLoaded || rawText.isBlank()) {
            return MetaScrubResult(0, false, rawText)
        }
        val raw = nativeMetaScrubText(rawText)
        val parts = raw.split("|", limit = 3)
        val removed = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val sanitized = parts.getOrNull(1) == "1"
        val cleaned = parts.getOrNull(2) ?: rawText
        return MetaScrubResult(removed, sanitized, cleaned)
    }

    data class PrivacyTelemetry(
        val clipsProcessed: Long,
        val invisibleCharsRemoved: Long,
        val urlsSanitized: Long,
        val secretsCaught: Long,
        val borealHits: Long,
        val borealReady: Boolean,
    )

    /**
     * Measured session counters from the live clipboard path. Null when the
     * native library is unavailable - the UI must show an offline state,
     * never a hardcoded reassuring one.
     */
    fun privacyTelemetry(): PrivacyTelemetry? {
        if (!isLoaded) return null
        val raw = nativePrivacyTelemetry() ?: return null
        val p = raw.split("|")
        if (p.size != 6) return null
        return PrivacyTelemetry(
            clipsProcessed = p[0].toLongOrNull() ?: 0L,
            invisibleCharsRemoved = p[1].toLongOrNull() ?: 0L,
            urlsSanitized = p[2].toLongOrNull() ?: 0L,
            secretsCaught = p[3].toLongOrNull() ?: 0L,
            borealHits = p[4].toLongOrNull() ?: 0L,
            borealReady = p[5] == "1",
        )
    }

    /**
     * Opens the hidden note page for [pin] from the encrypted [vault] bytes.
     * Returns the page text, or "" for an unused PIN (a fresh blank page) -
     * there is deliberately no "wrong PIN" outcome. See the note_vault Rust
     * module for the deniability model and its honest limits.
     */
    fun noteVaultOpen(vault: ByteArray, pin: String): String {
        if (!isLoaded) return ""
        return nativeNoteVaultOpen(vault, pin) ?: ""
    }

    /** Saves [content] as the page for [pin], returning new vault bytes to persist. */
    fun noteVaultSave(vault: ByteArray, pin: String, content: String): ByteArray {
        if (!isLoaded) return vault
        return nativeNoteVaultSave(vault, pin, content) ?: vault
    }

    /**
     * Seals [plaintext] to the developer's telemetry public key. Returns the
     * opaque sealed blob, or null when the native layer is unavailable - the
     * caller must then transmit nothing rather than fall back to plaintext.
     */
    fun sealTelemetry(plaintext: String): ByteArray? {
        if (!isLoaded) return null
        return nativeSealTelemetry(plaintext)
    }

    /** Result of an encrypt/decrypt: [value] on success, or [error] set. */
    data class CryptoResult(val value: String?, val error: String?) {
        val ok get() = value != null
    }

    private fun parseCrypto(raw: String?): CryptoResult = when {
        raw == null -> CryptoResult(null, "native layer unavailable")
        raw.startsWith("ERR:") -> CryptoResult(null, raw.removePrefix("ERR:"))
        else -> CryptoResult(raw, null)
    }

    /**
     * Encrypts [plaintext] with the given [scheme] ("passphrase" or
     * "publickey"). [secret] is the passphrase or the recipient's public
     * key. Returns armored ciphertext or an error - plaintext never leaves
     * the native layer except sealed.
     */
    fun cryptoEncrypt(scheme: String, plaintext: String, secret: String): CryptoResult {
        if (!isLoaded) return CryptoResult(null, "native layer unavailable")
        return parseCrypto(nativeCryptoEncrypt(scheme, plaintext, secret))
    }

    /** Decrypts [armored] with [scheme]; [secret] is the passphrase or your private key. */
    fun cryptoDecrypt(scheme: String, armored: String, secret: String): CryptoResult {
        if (!isLoaded) return CryptoResult(null, "native layer unavailable")
        return parseCrypto(nativeCryptoDecrypt(scheme, armored, secret))
    }

    /** "passphrase" | "publickey" | "" for a piece of text (auto-detect decrypt path). */
    fun cryptoScheme(text: String): String {
        if (!isLoaded) return ""
        return nativeCryptoScheme(text) ?: ""
    }

    /** Generates a fresh identity keypair. Returns (privateHex, publicKey) or null. */
    fun cryptoGenerateKeypair(): Pair<String, String>? {
        if (!isLoaded) return null
        val raw = nativeCryptoGenerateKeypair() ?: return null
        val parts = raw.split("|", limit = 2)
        return if (parts.size == 2) parts[0] to parts[1] else null
    }

    /** Derives the shareable public key from a stored private key, or null if malformed. */
    fun cryptoDerivePublic(privateHex: String): String? {
        if (!isLoaded) return null
        val raw = nativeCryptoDerivePublic(privateHex) ?: return null
        return if (raw.startsWith("ERR:")) null else raw
    }

    fun scanThreats(rawText: String): List<ThreatResult> {
        if (!isLoaded || rawText.isBlank()) return emptyList()
        val rawMatches = nativeScanThreats(rawText)
        return rawMatches.mapNotNull { entry ->
            val parts = entry.split(":", limit = 3)
            if (parts.size == 3) {
                ThreatResult(parts[0], parts[1], parts[2])
            } else {
                null
            }
        }
    }

    fun generateQrMatrix(data: String): String {
        if (!isLoaded || data.isBlank()) return ""
        return nativeGenerateQrMatrix(data)
    }

    fun createSyncBundle(keyHex: String, rawData: String, chunkSize: Int = 128): List<String> {
        if (!isLoaded || rawData.isBlank()) return emptyList()
        return nativeCreateSyncBundle(keyHex, rawData, chunkSize).toList()
    }

    fun reassembleSyncBundle(keyHex: String, frames: List<String>): String {
        if (!isLoaded || frames.isEmpty()) return ""
        return nativeReassembleSyncBundle(keyHex, frames.toTypedArray())
    }

    data class GlidePoint(val x: Float, val y: Float, val timestamp: Long = 0L)

    fun glideSetLayout(
        codes: IntArray,
        chars: String,
        xs: FloatArray,
        ys: FloatArray,
        widths: FloatArray,
        heights: FloatArray,
    ) {
        if (!isLoaded) return
        nativeGlideSetLayout(codes, chars, xs, ys, widths, heights)
    }

    /** Glide match result: candidate words plus whether the best one is a
     * solid word safe to auto-commit. A display-only set (all junk-band
     * shape fits) must never be committed over the user's stroke. */
    data class GlideResult(val words: List<String>, val commitSafe: Boolean)

    fun glideMatch(points: List<GlidePoint>, maxResults: Int = 5, prevWord: String = ""): GlideResult {
        if (!isLoaded || points.size < 2) return GlideResult(emptyList(), false)
        val xs = FloatArray(points.size) { points[it].x }
        val ys = FloatArray(points.size) { points[it].y }
        val times = LongArray(points.size) { points[it].timestamp }
        val raw = nativeGlideMatch(xs, ys, times, maxResults, prevWord).toList()
        // Leading empty string is the native sentinel for "display-only".
        return if (raw.firstOrNull() == "") {
            GlideResult(raw.drop(1), commitSafe = false)
        } else {
            GlideResult(raw, commitSafe = raw.isNotEmpty())
        }
    }

    @JvmStatic
    private external fun nativeGlideSetLayout(
        codes: IntArray,
        chars: String,
        xs: FloatArray,
        ys: FloatArray,
        widths: FloatArray,
        heights: FloatArray,
    )

    @JvmStatic
    private external fun nativeGlideMatch(
        xs: FloatArray,
        ys: FloatArray,
        times: LongArray,
        maxResults: Int,
        prevWord: String,
    ): Array<String>

    @JvmStatic
    /** The user rejected this correction for this typed token (backspace
     * revert). Two rejections and the engine stops auto-committing that
     * pair; the word stays a plain suggestion. */
    /** Returns true once the user has refused this correction often enough to retire it. */
    fun recordRejectedCorrection(typo: String, wrongSuggestion: String): Boolean {
        if (!isLoaded) return false
        return nativeNlpRecordRejectedCorrection(typo.trim(), wrongSuggestion.trim())
    }

    @JvmStatic
    private external fun nativeNlpRecordRejectedCorrection(typo: String, wrongSuggestion: String): Boolean

    fun recordPersonalCorrection(typo: String, intended: String) {
        if (!isLoaded || typo.isBlank() || intended.isBlank() || typo.equals(intended, ignoreCase = true)) return
        // Same door as insertWord: a retyped key, seed word or anything the
        // secret inspector flags is never learned, boosted or persisted
        // (review 2026-09-13).
        if (inspectSecret(typo).isSecretDetected || inspectSecret(intended).isSecretDetected) return
        nativeNlpRecordPersonalCorrection(typo.trim(), intended.trim())
    }

    private external fun nativeNlpRecordPersonalCorrection(typo: String, intended: String)

    private external fun nativeNlpInsertWord(word: String, frequency: Int)

    private external fun nativeNlpIsKnownWord(word: String): Boolean

    private external fun nativeNlpIsLearnedWord(word: String): Boolean

    private external fun nativeNlpForgetWord(word: String)

    private external fun nativeNlpRetroWordFix(prev: String, next: String): String

    private external fun nativeNlpLoadDictBlob(data: ByteArray): Int

    private external fun nativeHitSetKeys(rects: FloatArray, chars: String): Int

    private external fun nativeHitExportOffsets(): ByteArray

    private external fun nativeHitImportOffsets(data: ByteArray): Int

    private external fun nativeHitTest(generation: Int, x: Float, y: Float): Int

    private external fun nativeNlpMergeRepair(preceding: String, prevWord: String, current: String): String

    private external fun nativeNlpMergeRepair3(preceding: String, first: String, second: String, third: String): String

    private external fun nativeNlpRecordPersonalBigram(prevWord: String, nextWord: String)

    private external fun nativeNlpExportLearned(): ByteArray

    private external fun nativeNlpImportLearned(data: ByteArray): Int

    private external fun nativeNlpLoadBigramBlob(data: ByteArray): Int

    private external fun nativeNlpSuggestCtx(query: String, prevWord: String, limit: Int, includePersonal: Boolean): Array<String>

    @JvmStatic
    private external fun nativeNlpSuggest(query: String, limit: Int): Array<String>

    @JvmStatic
    private external fun nativeNlpPredictNextLetterWords(query: String, prevWord: String): Array<String>

    @JvmStatic
    private external fun nativeComposerAction(kind: String, preceding: String, toInsert: String): String?
    private external fun nativeComposerRegisterRules(rulesBlob: String): Long
    private external fun nativeComposerActionRules(handle: Long, preceding: String, toInsert: String): String?
    private external fun nativeSanitizeUrl(rawUrl: String): String

    @JvmStatic
    private external fun nativeSanitizeText(rawText: String): String

    @JvmStatic
    private external fun nativeMetaScrubText(rawText: String): String

    @JvmStatic
    private external fun nativeInspectSecret(rawText: String): String

    @JvmStatic
    private external fun nativeScanThreats(rawText: String): Array<String>
    private external fun nativePrivacyTelemetry(): String?
    private external fun nativeNoteVaultOpen(vault: ByteArray, pin: String): String?
    private external fun nativeNoteVaultSave(vault: ByteArray, pin: String, content: String): ByteArray?
    private external fun nativeSealTelemetry(plaintext: String): ByteArray?
    private external fun nativeCryptoEncrypt(scheme: String, plaintext: String, secret: String): String?
    private external fun nativeCryptoDecrypt(scheme: String, armored: String, secret: String): String?
    private external fun nativeCryptoScheme(text: String): String?
    private external fun nativeCryptoGenerateKeypair(): String?
    private external fun nativeCryptoDerivePublic(privateHex: String): String?

    @JvmStatic
    private external fun nativeGenerateQrMatrix(data: String): String

    @JvmStatic
    private external fun nativeCreateSyncBundle(keyHex: String, rawData: String, chunkSize: Int): Array<String>

    @JvmStatic
    private external fun nativeReassembleSyncBundle(keyHex: String, frames: Array<String>): String

    @JvmStatic
    external fun nativePgponyGenerateKeypair(): Array<String>

    @JvmStatic
    external fun nativePgponyEncrypt(plaintext: String, recipientPubkey: String): String?

    @JvmStatic
    external fun nativePgponyDecrypt(armoredText: String, privateKeyHex: String): String?

    @JvmStatic
    external fun nativePgponyIsArmored(text: String): Boolean

    fun pgponyGenerateKeypair(): Pair<String, String>? {
        if (!isAvailable()) return null
        val arr = nativePgponyGenerateKeypair()
        if (arr.size >= 2) {
            return Pair(arr[0], arr[1])
        }
        return null
    }

    fun pgponyEncrypt(plaintext: String, recipientPubkey: String): String? {
        if (!isAvailable()) return null
        return nativePgponyEncrypt(plaintext, recipientPubkey)
    }

    fun pgponyDecrypt(armoredText: String, privateKeyHex: String): String? {
        if (!isAvailable()) return null
        return nativePgponyDecrypt(armoredText, privateKeyHex)
    }

    fun pgponyIsArmored(text: String): Boolean {
        if (!isAvailable()) return false
        return nativePgponyIsArmored(text)
    }

    /**
     * Scrubs incoming clipboard text (invisible characters, URL trackers)
     * and classifies its sensitivity (Secret Shield + OTP heuristics) in a
     * single native call — the entry point for the copy path.
     */
    fun clipboardProcessText(rawText: String): ClipboardIncoming {
        if (!isLoaded || rawText.isBlank()) return ClipboardIncoming(rawText, false)
        val raw = nativeClipboardProcessText(rawText)
        if (raw.isNullOrEmpty()) return ClipboardIncoming(rawText, false)
        return ClipboardIncoming(raw.substring(1), raw[0] == '1')
    }

    /**
     * Retention sweep over the clipboard history: ids of clips the enabled
     * rules (size limit / age expiry / sensitive TTL) say to remove.
     * [flags] carries bit 0 = pinned, bit 1 = sensitive per clip.
     */
    fun clipboardRetentionSweep(
        ids: LongArray,
        flags: IntArray,
        createdMs: LongArray,
        nowMs: Long,
        limitEnabled: Boolean,
        maxUnpinned: Int,
        expiryEnabled: Boolean,
        expiryAfterMs: Long,
        sensitiveEnabled: Boolean,
        sensitiveAfterMs: Long,
    ): LongArray {
        if (!isLoaded || ids.isEmpty()) return LongArray(0)
        return nativeClipboardRetentionSweep(
            ids, flags, createdMs, nowMs,
            limitEnabled, maxUnpinned,
            expiryEnabled, expiryAfterMs,
            sensitiveEnabled, sensitiveAfterMs,
        ) ?: LongArray(0)
    }

    /**
     * Index of the first history clip duplicating the incoming one, or -1.
     * [contents] carries the text for text clips and the URI string for
     * media clips (empty string for absent values).
     */
    fun clipboardFindDuplicate(
        kinds: IntArray,
        contents: Array<String>,
        newKind: Int,
        newContent: String,
    ): Int {
        if (!isLoaded || kinds.isEmpty()) return -1
        return nativeClipboardFindDuplicate(kinds, contents, newKind, newContent)
    }

    /**
     * Display group per history clip: 0 pinned, 1 recent, 2 other.
     * [flags] carries bit 0 = pinned. Returns an empty array when the
     * native library is unavailable — callers degrade gracefully.
     */
    fun clipboardClassifyHistory(flags: IntArray, createdMs: LongArray, nowMs: Long): ByteArray {
        if (!isLoaded || flags.isEmpty()) return ByteArray(0)
        return nativeClipboardClassifyHistory(flags, createdMs, nowMs) ?: ByteArray(0)
    }

    /** AOSP-semantics MIME comparison where [desired] may be a pattern. */
    fun clipboardCompareMimeTypes(concrete: String, desired: String): Boolean {
        if (!isLoaded) return desired == "*/*" || concrete == desired
        return nativeClipboardCompareMimeTypes(concrete, desired)
    }

    @JvmStatic
    private external fun nativeClipboardProcessText(rawText: String): String?

    @JvmStatic
    private external fun nativeClipboardRetentionSweep(
        ids: LongArray,
        flags: IntArray,
        createdMs: LongArray,
        nowMs: Long,
        limitEnabled: Boolean,
        maxUnpinned: Int,
        expiryEnabled: Boolean,
        expiryAfterMs: Long,
        sensitiveEnabled: Boolean,
        sensitiveAfterMs: Long,
    ): LongArray?

    @JvmStatic
    private external fun nativeClipboardFindDuplicate(
        kinds: IntArray,
        contents: Array<String>,
        newKind: Int,
        newContent: String,
    ): Int

    @JvmStatic
    private external fun nativeClipboardClassifyHistory(
        flags: IntArray,
        createdMs: LongArray,
        nowMs: Long,
    ): ByteArray?

    @JvmStatic
    private external fun nativeClipboardCompareMimeTypes(concrete: String, desired: String): Boolean

    fun toBritishSpelling(word: String): String? {
        if (!isAvailable()) return null
        val res = nativeToBritishSpelling(word)
        return if (res.isNullOrEmpty()) null else res
    }

    private external fun nativeToBritishSpelling(word: String): String?

    @JvmStatic
    private external fun nativeRecordTouchHit(ch: Int, x: Float, y: Float, major: Float, minor: Float, orientation: Float)

    @JvmStatic
    private external fun nativeGetTouchOffset(ch: Int): FloatArray

    @JvmStatic
    private external fun nativeGetTouchOffsets(codes: IntArray): FloatArray

    @JvmStatic
    private external fun nativeGetAllTouchOffsets(): Array<String>?
}
