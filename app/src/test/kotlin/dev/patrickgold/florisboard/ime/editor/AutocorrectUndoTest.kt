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

    /** A punctuation key, with or without the space the keyboard adds. */
    fun mark(mark: String, space: String = " ") {
        val cursor = text.length
        text += mark + space
        undo.onTextCommitted(mark, cursor, mark + space)
    }

    fun autocorrectAtMark(typed: String, to: String, mark: String, space: String = " ") {
        text += to
        undo.arm(typed, to, text.length, WordSuggestionCandidate(to))
        mark(mark, space)
    }

    /** The end of a word: the word kept here, and whether it counts against the correction. */
    fun ends(isDecisive: Boolean = true) =
        undo.wordEnds(text.length, text, isDecisive)?.let { it.endsHere to it.isRefusal }
}

class AutocorrectUndoTest : FunSpec({
    test("one backspace after the space gives the typed word back, and it stays") {
        with(UndoField("my ")) {
            autocorrect("galah", "gala")
            text shouldBe "my gala "
            back() shouldBe "galah"
            text shouldBe "my galah"
            ends() shouldBe (true to true)
        }
    }

    test("a kept word stays kept however often its end is reached, and counts once") {
        with(UndoField("my ")) {
            autocorrect("galah", "gala")
            back()
            ends() shouldBe (true to true)
            insert(" ")
            back() shouldBe null
            ends(isDecisive = false) shouldBe (true to false)
            ends() shouldBe (true to false)
        }
    }

    test("taking the space off to add a comma does not count against a good correction") {
        with(UndoField()) {
            autocorrect("teh", "the")
            back()
            ends(isDecisive = false) shouldBe (true to false)
            mark(",")
            for (c in "and") insert(c.toString())
            ends() shouldBe (false to false)
        }
    }

    test("a correction made by the full stop is refused by typing the word again") {
        with(UndoField("my ")) {
            autocorrectAtMark("galah", "gala", ".")
            repeat("gala. ".length) { back() shouldBe null }
            text shouldBe "my "
            for (c in "galah") insert(c.toString())
            ends(isDecisive = false) shouldBe (true to true)
            mark(".")
            text shouldBe "my galah. "
        }
    }

    test("deleting the space after a good correction and its full stop brings no typo back") {
        with(UndoField("in ")) {
            autocorrectAtMark("teh", "the", ".")
            back() shouldBe null
            text shouldBe "in the."
            mark(".", space = "")
            ends() shouldBe null
        }
    }

    test("once they have written on, clearing it all and starting again refuses nothing") {
        with(UndoField()) {
            autocorrectAtMark("Im", "I'm", ",")
            for (c in "ok") insert(c.toString())
            repeat(text.length) { back() }
            for (c in "Im") insert(c.toString())
            ends() shouldBe null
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
            ends() shouldBe (true to true)
        }
        with(UndoField("a ")) {
            autocorrect("galah", "gala")
            back()
            insert("s")
            ends() shouldBe null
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

    test("a first capital is not taken back, an acronym is") {
        for ((typed, to) in listOf("i" to "I", "sarah" to "Sarah")) {
            with(UndoField()) {
                autocorrect(typed, to)
                back() shouldBe null
                text shouldBe to
            }
        }
        with(UndoField()) {
            autocorrect("ssh", "SSH")
            back() shouldBe "ssh"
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
