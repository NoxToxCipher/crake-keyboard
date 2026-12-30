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

package dev.patrickgold.florisboard.ime.keyboard

import android.text.InputType
import dev.patrickgold.florisboard.ime.editor.InputAttributes
import dev.patrickgold.florisboard.ime.nlp.endsWithWholeWord
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class SentenceCapitalTest : FunSpec({
    fun field(variation: Int, type: Int = InputType.TYPE_CLASS_TEXT) = InputAttributes.wrap(type or variation)

    test("ordinary text starts with a capital") {
        for (v in listOf(InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT)) {
            withClue(v) { allowsSentenceCapital(field(v), isTextKnown = true) shouldBe true }
        }
    }

    test("passwords, addresses and numbers do not") {
        for (v in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )) withClue(v) { allowsSentenceCapital(field(v), isTextKnown = true) shouldBe false }
        allowsSentenceCapital(field(0, InputType.TYPE_CLASS_NUMBER), isTextKnown = true) shouldBe false
    }

    test("nothing is assumed about text that cannot be read") {
        allowsSentenceCapital(field(0), isTextKnown = false) shouldBe false
    }

    test("a glided word is told from a longer one that ends the same") {
        endsWithWholeWord("switch it on", "on") shouldBe true
        endsWithWholeWord("on", "on") shouldBe true
        endsWithWholeWord("(on", "on") shouldBe true
        endsWithWholeWord("an ion", "on") shouldBe false
        endsWithWholeWord("switch it on ", "on") shouldBe false
        endsWithWholeWord("on", "") shouldBe false
    }
})
