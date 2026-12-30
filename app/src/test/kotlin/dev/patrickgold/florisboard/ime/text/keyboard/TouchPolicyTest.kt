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

package dev.patrickgold.florisboard.ime.text.keyboard

import dev.patrickgold.florisboard.ime.text.key.KeyCode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TouchPolicyTest : FunSpec({
    test("a held letter and a resting space are typed before the next key, in order") {
        finishesWhenNextFingerLands('a'.code, isCharacter = true, isInUse = false) shouldBe true
        finishesWhenNextFingerLands(KeyCode.SPACE, isCharacter = false, isInUse = false) shouldBe true
    }

    test("a space bar moving the cursor, shift and backspace stay held") {
        finishesWhenNextFingerLands(KeyCode.SPACE, isCharacter = false, isInUse = true) shouldBe false
        finishesWhenNextFingerLands(KeyCode.SHIFT, isCharacter = false, isInUse = false) shouldBe false
        finishesWhenNextFingerLands(KeyCode.DELETE, isCharacter = false, isInUse = false) shouldBe false
    }

    test("a label that would cover a better one is left out") {
        val labels = listOf(FlickLabel(0, 300f, 120), FlickLabel(0, 400f, 120), FlickLabel(1, 400f, 120), FlickLabel(0, 520f, 120))
        placeFlickLabels(labels, maxWidth = 1080, padding = 5) shouldBe listOf(240, null, 340, 460)
    }

    test("labels whose empty sides overlap may both stand") {
        placeFlickLabels(listOf(FlickLabel(0, 300f, 100), FlickLabel(0, 392f, 100)), 1080, padding = 5) shouldBe listOf(250, 342)
    }

    test("no label runs off either edge") {
        placeFlickLabels(listOf(FlickLabel(0, 20f, 200), FlickLabel(0, 1060f, 200)), 1080, padding = 5) shouldBe listOf(0, 880)
        placeFlickLabels(listOf(FlickLabel(0, 20f, 2000)), 1080, padding = 5) shouldBe listOf(0)
    }
})
