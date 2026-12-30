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

package dev.patrickgold.florisboard.ime.text.gestures

import dev.patrickgold.florisboard.ime.text.gestures.GlideTypingGesture.Detector.Companion.isLateWordFlick
import dev.patrickgold.florisboard.ime.text.gestures.SwipeGesture.Detector.Companion.moveStartSlop
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class LateWordFlickTest : FunSpec({
    test("a slow straight flick is still a flick") {
        isLateWordFlick(0f, -50f, 50f, 200) shouldBe true
        isLateWordFlick(8f, -48f, 50f, 260) shouldBe true
    }

    test("a glide is not: slanted, long, curved or unhurried") {
        isLateWordFlick(20f, -56.9f, 60.3f, 200) shouldBe false
        isLateWordFlick(0f, -114f, 114f, 250) shouldBe false
        isLateWordFlick(0f, -50f, 75f, 200) shouldBe false
        isLateWordFlick(0f, -50f, 50f, 400) shouldBe false
        isLateWordFlick(0f, 50f, 50f, 200) shouldBe false
    }

    test("a tap that drifts does not start moving the cursor") {
        moveStartSlop(32.0) shouldBe 22.0
        moveStartSlop(60.0) shouldBe 30.0
    }
})
