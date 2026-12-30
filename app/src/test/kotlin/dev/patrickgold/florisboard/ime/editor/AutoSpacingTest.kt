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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private const val MARKS = ".,?‽!\"%)]}»"

/** Types [keys] one by one, the way commitChar spaces them; a typed space right after one is absorbed. */
private fun typed(keys: String): String {
    var text = ""
    var own = false
    for (c in keys) {
        if (c == ' ' && own) {
            own = false
            continue
        }
        val before = if (own) text.dropLast(1) else text
        val after = wantsSpaceAfter(c, before, MARKS)
        text = (if (after) before else text) + c + if (after) " " else ""
        own = after
    }
    return text
}

class AutoSpacingTest : FunSpec({
    test("sentences get their space, and pressing space as well does not make two") {
        for ((keys, wanted) in listOf(
            "ok.then" to "ok. then",
            "ok. then" to "ok. then",
            "ok,see" to "ok, see",
            "ok, see" to "ok, see",
            "at 7?yep" to "at 7? yep",
            "7pm. ok" to "7pm. ok",
            "he said, \"yes\" ok" to "he said, \"yes\" ok",
            "\"Really?\" ok" to "\"Really?\" ok",
            "(yes) ok" to "(yes) ok",
            "thanks @mike. ok" to "thanks @mike. ok",
            "plan A. ok" to "plan A. ok",
            "50% off" to "50% off",
        )) {
            typed(keys) shouldBe wanted
        }
    }

    test("addresses, links, numbers and abbreviations stay in one piece") {
        for (keys in listOf(
            "john@gmail.com",
            "john@outlook.com.au",
            "https://youtu.be/ab?t=5",
            "www.google.com.au",
            "Www.google.com",
            "3.5 and 1,000",
            "v2.1",
            "at 5 p.m. ok",
            "e.g. this",
            "E.g. this",
            ".gitignore",
            "Q&A and B&B",
            "fish & chips",
        )) {
            typed(keys) shouldBe keys
        }
    }
})
