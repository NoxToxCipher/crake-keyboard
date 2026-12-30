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

package dev.patrickgold.florisboard.ime.editor

import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate

/**
 * One backspace straight after the keyboard changed a word gives back the word
 * that was typed, and the next space leaves it alone.
 *
 * This used to live in PhantomSpaceState, which the space that TRIGGERS the
 * correction resets, so it never once worked: a wrong correction could not be
 * refused, and came back on every retype (found 2026-12-30).
 *
 * Only the keyboard's own changes are covered. Backspace after a word the
 * person tapped means "take the space off", and must not undo their choice.
 */
class AutocorrectUndo {
    /**
     * @property original what was typed.
     * @property committed what stands in its place, with whatever ended it.
     * @property cursor where the cursor sits while nothing else has happened.
     */
    data class Change(
        val original: String,
        val committed: String,
        val cursor: Int,
        val candidate: SuggestionCandidate,
    ) {
        val start get() = cursor - committed.length

        fun with(ending: String) =
            copy(committed = committed + ending, cursor = cursor + ending.length)
    }

    /**
     * @property endsHere the cursor stands right behind the word, so whatever
     *   ends it now must not correct it.
     * @property isRefusal the person has shown that they want this word and
     *   not the correction. True once per change.
     */
    data class Kept(val change: Change, val endsHere: Boolean, val isRefusal: Boolean)

    /** One backspace gives the word back. */
    private var armed: Change? = null

    /**
     * The same, but a mark or an emoji ended the word. Backspace is then as
     * likely to be after the space the keyboard put behind the full stop, so
     * the word does not come back by itself. Typing it again does it.
     */
    private var ended: Change? = null

    /** Given back or being erased: if the word stands here again it is meant. */
    private var takenBack: Change? = null
    private var isTypedAgain = false
    private var isRefusalReported = false

    /** The keyboard has just replaced [original] with [committed]. */
    fun arm(original: String, committed: String, cursor: Int, candidate: SuggestionCandidate) {
        // "i" -> "I" and "sarah" -> "Sarah": giving the small letter back would
        // only get in the way of deleting the space. "ssh" -> "SSH" is another
        // matter, that one may be meant.
        val onlyCapitalised = committed.trim() == original.trim().replaceFirstChar { it.uppercase() }
        val worthUndoing = original.isNotBlank() && original != committed && !onlyCapitalised
        armed = if (worthUndoing) Change(original, committed, cursor, candidate) else null
        ended = null
    }

    /**
     * [text] went in at [cursor] and, with any space the keyboard put around
     * it, left [inserted] there. What ends the word belongs to the change;
     * anything after that means the person has moved on.
     */
    fun onTextCommitted(text: String, cursor: Int, inserted: String = text) {
        val change = armed?.takeIf {
            cursor == it.cursor && !it.committed.endsWith(' ') && inserted.startsWith(text) &&
                text.none { c -> c.isLetterOrDigit() || c in "'’" }
        }?.with(inserted)
        armed = change?.takeIf { text == " " }
        ended = change?.takeIf { text != " " }
    }

    /** A word further left changed length by [delta]. */
    fun onTextBeforeShifted(delta: Int) {
        armed = armed?.let { it.copy(cursor = it.cursor + delta) }
    }

    /** Anything that is not a backspace right after the change ends the offer. */
    fun disarm() {
        armed = null
        ended = null
    }

    fun reset() {
        disarm()
        takenBack = null
    }

    /** The change to take back now, or null when backspace is just backspace. */
    fun takeBack(cursor: Int, textBefore: String): Change? {
        fun Change.isUntouched() = this.cursor == cursor && textBefore.endsWith(committed)
        val change = armed?.takeIf { it.isUntouched() }
        val erasing = ended?.takeIf { it.isUntouched() }
        disarm()
        (change ?: erasing)?.let {
            takenBack = it
            isTypedAgain = change == null
            isRefusalReported = false
        }
        return change
    }

    /**
     * Asked whenever a word ends. Answers while the word that was taken back
     * still stands where it was, typed again or left alone, however often its
     * end is reached.
     *
     * @param isDecisive true for a space or Enter. A comma is not: "the " +
     *   backspace + "," is how a comma is put after a word that had already
     *   been given its space, and must not teach the keyboard "teh". Typing
     *   the whole word again is decisive whatever ends it.
     */
    fun wordEnds(cursor: Int, textBefore: String, isDecisive: Boolean): Kept? {
        val change = takenBack ?: return null
        val at = change.start - (cursor - textBefore.length)
        val end = at + change.original.length
        val stands = at >= 0 && textBefore.startsWith(change.original, at) &&
            textBefore.getOrNull(end)?.let { it.isLetterOrDigit() || it in "'’" } != true
        if (!stands) {
            takenBack = null
            return null
        }
        val endsHere = end == textBefore.length
        val isRefusal = endsHere && (isDecisive || isTypedAgain) && !isRefusalReported
        if (isRefusal) isRefusalReported = true
        return Kept(change, endsHere, isRefusal)
    }
}
