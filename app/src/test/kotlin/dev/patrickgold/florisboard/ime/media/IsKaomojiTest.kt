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

package dev.patrickgold.florisboard.ime.media

import dev.patrickgold.florisboard.ime.media.emoji.isKaomoji
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File

class IsKaomojiTest : FunSpec({
    test("only the text faces of the shipped list are drawn as text faces") {
        val file = listOf("src/main/assets", "app/src/main/assets").map { File(it, "ime/media/emoji/root.txt") }.first { it.exists() }
        var section = ""
        val entries = file.readLines().mapNotNull { line ->
            when {
                line.startsWith("[") -> { section = line.trim('[', ']').lowercase(); null }
                line.isBlank() || line.startsWith("#") -> null
                else -> section to line.trim('\t').substringBefore(';')
            }
        }
        entries.filter { it.first.contains("kaomoji") }.shouldNotBeEmpty().forAll { isKaomoji(it.second) shouldBe true }
        val wrong = entries.filter { !it.first.contains("kaomoji") && isKaomoji(it.second) }
        withClue(wrong.take(10)) { wrong.size shouldBe 0 }
    }
})
