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
     * @property committed what stands in its place, with the space that ended it.
     * @property cursor where the cursor sits while nothing else has happened.
     */
    data class Change(
        val original: String,
        val committed: String,
        val cursor: Int,
        val candidate: SuggestionCandidate,
    ) {
        val start get() = cursor - committed.length
    }

    private var armed: Change? = null
    private var takenBack: Change? = null

    /** The keyboard has just replaced [original] with [committed]. */
    fun arm(original: String, committed: String, cursor: Int, candidate: SuggestionCandidate) {
        // "i" -> "I" is a matter of capitals; giving the small one back would
        // only get in the way of deleting the space.
        val worthUndoing = original.isNotBlank() && !original.equals(committed, ignoreCase = true)
        armed = if (worthUndoing) Change(original, committed, cursor, candidate) else null
    }

    /**
     * [text] is about to go in at [cursor]. The space that ends the word
     * belongs to the change; anything else means the person has moved on.
     */
    fun onTextCommitted(text: String, cursor: Int) {
        armed = armed
            ?.takeIf { text == " " && cursor == it.cursor && !it.committed.endsWith(' ') }
            ?.let { it.copy(committed = "${it.committed} ", cursor = cursor + 1) }
    }

    /** A word further left changed length by [delta]. */
    fun onTextBeforeShifted(delta: Int) {
        armed = armed?.let { it.copy(cursor = it.cursor + delta) }
    }

    /** Anything that is not a backspace right after the change ends the offer. */
    fun disarm() {
        armed = null
    }

    fun reset() {
        armed = null
        takenBack = null
    }

    /** The change to take back now, or null when backspace is just backspace. */
    fun takeBack(cursor: Int, textBefore: String): Change? {
        val change = armed?.takeIf { it.cursor == cursor && textBefore.endsWith(it.committed) }
        armed = null
        if (change != null) takenBack = change
        return change
    }

    /**
     * Asked once at the end of the next word. Returns the change that was taken
     * back when that same word still stands there, typed again or left alone:
     * the person means it, so it must not be corrected again.
     */
    fun keptWord(cursor: Int, textBefore: String): Change? {
        val change = takenBack
        takenBack = null
        return change?.takeIf {
            textBefore.endsWith(it.original) && cursor - it.original.length == it.start
        }
    }
}
