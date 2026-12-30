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
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * A text field that reports to the tracker in the order and with the
 * positions EditorInstance does. The old tests called the tracker by hand, in
 * a sequence the app never produced, and passed for months while it learned
 * nonsense on a real phone.
 */
private class Field(val variation: KeyVariation = KeyVariation.NORMAL) {
    var now = 0L
    var text = ""
    val learned = ArrayList<Pair<String, String>>()
    var depth = 0
    var delay = 0
    val tracker = TokenRewindTracker(clock = { now }).also {
        it.onCorrectionCaptured = { erased, replacement, d, c ->
            learned.add(erased to replacement)
            depth = d
            delay = c
        }
    }

    fun type(chars: String) {
        for (c in chars) {
            if (c == ' ' || c in ".,!?") reportTyped()
            text += c
        }
    }

    private fun reportTyped() {
        val body = text.trimEnd()
        val token = body.takeLastWhile { !it.isWhitespace() }
        if (token.isNotEmpty()) {
            tracker.onTokenCommitted(token, start = body.length - token.length, isRawTyping = true, keyVariation = variation)
        }
    }

    /** The engine replaces what was typed when [end] is pressed. */
    fun autocorrect(typed: String, to: String, end: Char = ' ') {
        type(typed)
        text = text.dropLast(typed.length)
        tracker.onTokenCommitted(to, start = text.length, learnAsCorrection = false, typedOriginal = typed)
        text += to
        type(end.toString())
    }

    /** A word tapped in the strip, which brings its own space. */
    fun tap(word: String) {
        text = text.dropLast(text.takeLastWhile { !it.isWhitespace() }.length)
        tracker.onTokenCommitted(word, start = text.length)
        text += word
        type(" ")
    }

    fun back(n: Int = 1) = repeat(n) {
        tracker.onTextDeleted(reached = text.length - 1, cursor = text.length, textBefore = text)
        text = text.dropLast(1)
    }

    fun clear() {
        tracker.onTextDeleted(reached = 0, cursor = text.length, textBefore = text)
        text = ""
    }
}

class TokenRewindTrackerTest : FunSpec({

    test("clearing two words and typing the first again teaches nothing") {
        // Field report 2026-12-30: 'beetle' became 'qld', and vice versa.
        for ((a, b) in listOf("beetle" to "qld", "qld" to "beetle")) {
            for (erase in listOf<Field.() -> Unit>({ back(a.length + b.length + 2) }, { clear() })) {
                with(Field()) {
                    type("$a $b ")
                    erase()
                    type("$a ")
                    learned shouldBe emptyList()
                }
                with(Field()) {
                    tap(a)
                    tap(b)
                    erase()
                    tap(a)
                    learned shouldBe emptyList()
                }
            }
        }
    }

    test("carrying on with a word after deleting its space teaches nothing") {
        // 'wild' became 'wild.exampleaccount': the full stop brought a space,
        // the space was deleted and the handle carried on.
        with(Field()) {
            type("wild. ")
            back()
            type("exampleaccount ")
            learned shouldBe emptyList()
        }
        with(Field()) {
            type("cat ")
            back()
            type("s ")
            learned shouldBe emptyList()
        }
    }

    test("ordinary typing teaches nothing") {
        with(Field()) {
            type("hello world ")
            learned shouldBe emptyList()
            tracker.getHistoryTokens() shouldBe listOf("hello", "world")
        }
    }

    test("a slip noticed two letters into the next word is learned, ended by a space") {
        with(Field()) {
            type("toi ar")
            back(6)
            type("you ")
            learned shouldBe listOf("toi" to "you")
            depth shouldBe 6
            delay shouldBe 2
        }
    }

    test("a slip noticed one word later is learned against the right word") {
        with(Field()) {
            type("thsi is ")
            back(8)
            type("this ")
            learned shouldBe listOf("thsi" to "this")
        }
        with(Field()) {
            type("so thsi is ")
            back(8)
            type("this ")
            learned shouldBe listOf("thsi" to "this")
        }
    }

    test("typing the same word again teaches nothing") {
        with(Field()) {
            type("test a")
            back(4)
            type("st ")
            learned shouldBe emptyList()
        }
    }

    test("an auto-committed replacement is not learned as the user's correction") {
        // Field loop 2026-09-13: "lile" -> "lille", recorded as their choice
        // and boosted each time.
        with(Field()) {
            type("like i")
            back(6)
            autocorrect("lile", "lille")
            learned shouldBe emptyList()
        }
    }

    test("erasing an engine word teaches the typed slip, never the engine's word") {
        for (end in listOf(' ', '.', ',')) {
            with(Field()) {
                autocorrect("thde", "this", end)
                back(5)
                type("the$end")
                learned shouldBe listOf("thde" to "the")
            }
        }
    }

    test("a tapped word is never a typo") {
        with(Field()) {
            tap("form")
            back(5)
            type("from ")
            learned shouldBe emptyList()
        }
    }

    test("an abandoned rewind does not jam the next one") {
        with(Field()) {
            type("one two ")
            back(4)
            now += 60_000
            type("three ")
            learned shouldBe emptyList()
            type("teh ")
            back(4)
            type("the ")
            learned shouldBe listOf("teh" to "the")
        }
    }

    test("a word put in earlier in the text is not mistaken for a replacement") {
        with(Field()) {
            type("see teh ")
            back(4)
            // the cursor is moved to the front and a word added there
            tracker.onTokenCommitted("I", start = 0, isRawTyping = true)
            tracker.onTokenCommitted("the", start = 4, isRawTyping = true)
            learned shouldBe emptyList()
        }
    }

    test("punctuation around a word does not hide the slip") {
        for ((typed, retyped) in listOf("teh, " to "the, ", "\"teh\" " to "\"the\" ", "(teh " to "(the ")) {
            with(Field()) {
                type("so $typed")
                back(typed.length)
                type(retyped)
                learned shouldBe listOf("teh" to "the")
            }
        }
        with(Field()) {
            type("\"")
            autocorrect("thde", "this", ',')
            type(" ")
            back(6)
            type("the ")
            learned shouldBe listOf("thde" to "the")
        }
    }

    test("a word that has moved is not taken for the one erased") {
        with(Field()) {
            type("teh ")
            // something was pasted in front of it, unseen by the tracker
            text = "my $text"
            back(4)
            type("the ")
            learned shouldBe emptyList()
        }
    }

    test("nothing typed in a password field is kept or learned") {
        with(Field(KeyVariation.PASSWORD)) {
            type("kookabura ")
            back(10)
            type("kookaburra ")
            learned shouldBe emptyList()
            tracker.getHistoryTokens() shouldBe emptyList()
        }
    }
})
