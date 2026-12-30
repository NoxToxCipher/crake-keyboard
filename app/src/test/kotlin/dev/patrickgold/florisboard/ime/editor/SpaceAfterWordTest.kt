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

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class SpaceAfterWordTest : FunSpec({
    test("a word put into the middle of a text brings a space only where one is missing") {
        for (next in listOf("", "word", "(see", "\"so", "'no'", "'tis")) withClue(next) { needsSpaceBefore(next) shouldBe true }
        for (next in listOf(" word", ", and", ".", "?", ")")) withClue(next) { needsSpaceBefore(next) shouldBe false }
        for (next in listOf("'s car", "\u2019s car", "'", "' she", "-known", "\u2026", "\u201D")) withClue(next) {
            needsSpaceBefore(next) shouldBe false
        }
    }

    test("the end of a line is like the end of the text") {
        for (next in listOf("\n\n-- \nName", "\nword", "\r\nword")) withClue(next) { needsSpaceBefore(next) shouldBe true }
    }

    test("a word finished inside quotes stays against the closing one") {
        needsSpaceBefore("\"", before = "she said \"hello") shouldBe false
        needsSpaceBefore("\"hello\"", before = "she said") shouldBe true
    }

    test("a glided word stands apart from a word, a mark or an emoji") {
        val marks = ".,;:?!&%)]}"
        for (before in listOf("word", "42", "end.", "\uD83D\uDE02", "\u2764\uFE0F", "\uD83C\uDDE6\uD83C\uDDFA", "\u2728", "\u2705", "1\uFE0F\u20E3")) {
            withClue(before) { endsWordForPhantomSpace(before.last(), marks) shouldBe true }
        }
        for (before in listOf("(", " ", "'", "/", "@", "-", "_", "\n")) {
            withClue(before) { endsWordForPhantomSpace(before.last(), marks) shouldBe false }
        }
    }
})
