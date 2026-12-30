/*
 * Copyright (C) 2026 The Crake Contributors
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

package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import org.florisboard.libnative.FlorisNative

/**
 * Learns from a word being erased and typed again: "thde ", back, "the ".
 *
 * Every committed word is remembered with the position it starts at. When a
 * later word starts at the exact position of one that was erased, it took its
 * place, and the pair goes to the engine (which still refuses a pair that does
 * not look like a slip) and to the flight recorder.
 *
 * Positions are the point. This used to pair the LAST word erased with
 * whatever was typed next, so clearing "beetle qld" and starting again with
 * "beetle" taught qld -> beetle, and clearing "qld beetle" taught the reverse
 * (field report 2026-12-30).
 */
class TokenRewindTracker(
    private val maxHistory: Int = 16,
    private val rewindTimeoutMs: Long = 15_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * @param typed what the person themselves typed for this token: the token
     *   when they typed it, what the engine replaced when it was auto-corrected
     *   ("thde" for "this"), and null for a word they tapped or glided. Only
     *   something typed can be a typo.
     */
    private class Token(val text: String, val start: Int, val typed: String?) {
        val end get() = start + text.length
    }

    private class Rewind(val partialNextWordChars: Int) {
        val erased = ArrayList<Token>()
        var depth = 0
        var lastDeletion = 0L
    }

    private val history = ArrayList<Token>()
    private var pending: Rewind? = null

    // Callback for testing & decoupling
    var onCorrectionCaptured: ((erased: String, replacement: String, rewindDepth: Int, cognitiveDelay: Int) -> Unit)? = null

    /**
     * @param start position in the editor of the first character of [token].
     * @param isRawTyping true when the person typed [token] letter by letter.
     * @param learnAsCorrection false when the ENGINE chose [token], or in
     *   incognito. It still ends the rewind but teaches nothing: recording the
     *   engine's own guess as the user's correction boosted a wrong word until
     *   it outranked the right one ("lile" -> "lille", 2026-09-13).
     * @param typedOriginal what stood in the field before the engine replaced
     *   it; erasing the engine's word and typing another teaches THAT pair.
     */
    @Synchronized
    fun onTokenCommitted(
        token: String,
        start: Int,
        isRawTyping: Boolean = false,
        keyVariation: KeyVariation = KeyVariation.NORMAL,
        packageName: String? = null,
        learnAsCorrection: Boolean = true,
        typedOriginal: String? = null,
    ) {
        if (keyVariation == KeyVariation.PASSWORD) {
            reset()
            return
        }
        // Quotes, brackets and the full stop are not part of the word.
        val lead = token.indexOfFirst { it.isLetterOrDigit() }
        if (lead < 0) return
        val text = token.substring(lead).trimEnd { !it.isLetterOrDigit() }
        @Suppress("NAME_SHADOWING") val start = start + lead
        // The space or full stop after an auto-correction reports the word a
        // second time, as if it had been typed. It was not.
        val last = history.lastOrNull()
        if (isRawTyping && last != null && last.end == start + text.length &&
            (last.text.endsWith(text) || text.endsWith(last.text))
        ) return

        val rewind = pending?.takeIf { clock() - it.lastDeletion <= rewindTimeoutMs }
        pending = null
        val erased = rewind?.erased?.firstOrNull { it.start == start }?.typed
        if (rewind != null && erased != null && learnAsCorrection &&
            erased.length >= 2 && text.length >= 2 && !erased.equals(text, ignoreCase = true)
        ) {
            onCorrectionCaptured?.invoke(erased, text, rewind.depth, rewind.partialNextWordChars)
            try {
                if (FlorisNative.isAvailable()) {
                    FlorisNative.recordPersonalCorrection(erased, text)
                }
            } catch (_: Throwable) {
                // Safety containment
            }
            FlightRecorderManager.logRetroactiveRewind(
                erasedToken = erased,
                replacementToken = text,
                rewindDepth = rewind.depth,
                cognitiveDelayChars = rewind.partialNextWordChars,
                keyVariation = keyVariation,
                packageName = packageName,
            )
        }

        // Text went in here, so every position from here on is out of date.
        history.removeAll { it.start >= start }
        if (history.size >= maxHistory) history.removeAt(0)
        history.add(
            Token(
                text = text,
                start = start,
                typed = if (isRawTyping) text.takeIf { learnAsCorrection } else typedOriginal?.trim()?.ifEmpty { null },
            )
        )
    }

    /**
     * The text from [reached] up to [cursor] is about to be deleted.
     *
     * @param textBefore what stands before [cursor] now. A remembered word
     *   that is no longer where it was (text pasted or typed in front of it)
     *   is forgotten and not taken for the one being erased.
     */
    @Synchronized
    fun onTextDeleted(reached: Int, cursor: Int, textBefore: CharSequence) {
        val now = clock()
        val rewind = pending?.takeIf { now - it.lastDeletion <= rewindTimeoutMs }
            ?: Rewind(partialNextWordChars = (cursor - 1 - (history.lastOrNull()?.end ?: cursor)).coerceAtLeast(0))
        pending = rewind
        rewind.depth++
        rewind.lastDeletion = now
        // Anything after the cursor is about to move; its position is void.
        history.removeAll { it.start >= cursor }
        while (history.isNotEmpty() && history.last().end > reached) {
            val token = history.removeAt(history.lastIndex)
            if (textBefore.startsWith(token.text, token.start - (cursor - textBefore.length))) {
                rewind.erased.add(token)
            }
        }
    }

    @Synchronized
    fun reset() {
        history.clear()
        pending = null
    }

    @Synchronized
    fun getHistoryTokens(): List<String> = history.map { it.text }
}
