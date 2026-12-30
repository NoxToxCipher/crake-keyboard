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

import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** A text field that talks to [AutocorrectUndo] in the order EditorInstance does. */
private class UndoField(var text: String = "") {
    val undo = AutocorrectUndo()

    fun autocorrect(typed: String, to: String) {
        text += to
        undo.arm(typed, to, text.length, WordSuggestionCandidate(to))
        insert(" ")
    }

    fun insert(s: String) {
        undo.onTextCommitted(s, text.length)
        text += s
    }

    /** One backspace: the word that came back, or null when it only deleted. */
    fun back(): String? {
        val change = undo.takeBack(text.length, text)
        if (change == null) {
            undo.disarm()
            text = text.dropLast(1)
            return null
        }
        text = text.dropLast(change.committed.length) + change.original
        return change.original
    }

    fun kept() = undo.keptWord(text.length, text)?.original
}

class AutocorrectUndoTest : FunSpec({
    test("one backspace after the space gives the typed word back, and it stays") {
        with(UndoField("my ")) {
            autocorrect("galah", "gala")
            text shouldBe "my gala "
            back() shouldBe "galah"
            text shouldBe "my galah"
            kept() shouldBe "galah"
            // asked once only
            kept() shouldBe null
        }
    }

    test("the second backspace is an ordinary one") {
        with(UndoField()) {
            autocorrect("galah", "gala")
            back()
            back() shouldBe null
            text shouldBe "gala"
        }
    }

    test("retyping the same word after taking it back keeps it, another word does not") {
        with(UndoField("a ")) {
            autocorrect("galah", "gala")
            back()
            repeat(5) { back() }
            for (c in "galah") insert(c.toString())
            kept() shouldBe "galah"
        }
        with(UndoField("a ")) {
            autocorrect("galah", "gala")
            back()
            insert("s")
            kept() shouldBe null
        }
    }

    test("typing on, a second space or a moved cursor ends the offer") {
        for (after in listOf("s", " ", ".", "\n")) {
            with(UndoField()) {
                autocorrect("galah", "gala")
                insert(after)
                back() shouldBe null
            }
        }
        with(UndoField("one two ")) {
            autocorrect("galah", "gala")
            undo.takeBack(cursor = 4, textBefore = "one ") shouldBe null
        }
    }

    test("a change of capitals is not an auto-correction to undo") {
        with(UndoField()) {
            autocorrect("i", "I")
            back() shouldBe null
            text shouldBe "I"
        }
    }

    test("the word before it changing length does not lose the offer") {
        with(UndoField("its ")) {
            autocorrect("goimg", "going")
            text = "it's going "
            undo.onTextBeforeShifted(1)
            back() shouldBe "goimg"
            text shouldBe "it's goimg"
        }
    }
})
