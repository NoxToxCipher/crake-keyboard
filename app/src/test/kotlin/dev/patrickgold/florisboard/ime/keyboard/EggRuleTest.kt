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

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class EggRuleTest : FunSpec({
    val rink = EggRule(listOf("rink", "egg", "train", "sun conure"))
    fun typed(text: String) = rink.matches(eggProbe(text, previousLength = text.length - 1))

    test("a finished word or phrase is recognised") {
        for (text in listOf("rink ", "the Rink.", "to the rink\n", "\"egg\n", "my sun conure!", "(train ")) {
            withClue(text) { typed(text) shouldBe true }
        }
    }

    test("part of another word is not, nor one still being typed") {
        for (text in listOf("drink ", "begging", "begg ", "training ", "strain ", "rink", "train", "", " ")) {
            withClue(text) { typed(text) shouldBe false }
        }
    }

    test("a word that lands whole is finished at once") {
        rink.matches(eggProbe("at the rink", previousLength = 7)) shouldBe true
        rink.matches(eggProbe("at the drink", previousLength = 7)) shouldBe false
        rink.matches(eggProbe("at the rink", previousLength = -1)) shouldBe false
        rink.matches(eggProbe("", previousLength = 5)) shouldBe false
    }

    test("an ending can stand in for the space") {
        val love = EggRule(listOf("love you"), endings = listOf("❤️"))
        love.matches(eggProbe("I love you❤️", 10)) shouldBe true
        love.matches(eggProbe("I love you ", 10)) shouldBe true
        love.matches(eggProbe("glove you ", 9)) shouldBe false
    }
})
