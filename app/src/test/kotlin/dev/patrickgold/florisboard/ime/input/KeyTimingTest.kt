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

package dev.patrickgold.florisboard.ime.input

import dev.patrickgold.florisboard.ime.keyboard.KeyData
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class KeyTimingTest : FunSpec({
    test("keys a thumb rests on take longer to open their menu") {
        longPressFactor('a'.code) shouldBe 1.0f
        listOf(','.code, '.'.code, KeyCode.ENTER).forEach { longPressFactor(it) shouldBe 1.75f }
        listOf(KeyCode.SPACE, KeyCode.SHIFT).forEach { longPressFactor(it) shouldBe 2.5f }
        // In an address field the comma's place holds one of these.
        listOf('@'.code, '/'.code).forEach {
            longPressFactor(it, KeyData.GROUP_LEFT) shouldBe 1.75f
            longPressFactor(it) shouldBe 1.0f
        }
    }

    test("only a held backspace speeds up, and not at once") {
        repeatDelayAfter(5, KeyCode.DELETE, 50) shouldBe 50
        repeatDelayAfter(30, KeyCode.DELETE, 50) shouldBe 25
        listOf(KeyCode.ARROW_LEFT, KeyCode.DELETE_WORD, KeyCode.UNDO).forEach { repeatDelayAfter(30, it, 50) shouldBe 50 }
    }
})
