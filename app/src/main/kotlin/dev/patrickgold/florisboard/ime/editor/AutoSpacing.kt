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

private val InnerDot = """[\p{L}\p{N}]\.[\p{L}\p{N}]""".toRegex()

/** The straight quote looks the same at both ends: an even count so far means the next one opens. */
internal fun quoteOpens(before: String): Boolean =
    before.substringAfterLast('\n').count { it == '"' } % 2 == 0

/**
 * Whether the keyboard adds a space after [mark], typed at the end of [before].
 *
 * The whole unbroken run is judged, not the "current word": word segmentation
 * stops at '@' and '/', so the old test for them never saw either, and
 * "john@gmail.com" became "john@gmail. Com".
 *
 * @param before the text up to the cursor, without the keyboard's own space.
 * @param marks the marks that take a space in the active punctuation rule.
 */
internal fun wantsSpaceAfter(mark: Char, before: String, marks: String): Boolean {
    if (mark !in marks || before.isEmpty() || before.last().isWhitespace()) return false
    if (mark == '"' && quoteOpens(before)) return false
    val run = before.takeLastWhile { !it.isWhitespace() }
    if (run.contains("://") || run.startsWith("www", ignoreCase = true)) return false
    if (run.length > 1 && run[0] in "./" && run[1].isLetter()) return false
    return when (mark) {
        '?', '!', '‽' -> true
        ',' -> !run.last().isDigit()
        '.' -> {
            val letter = run.trimStart { !it.isLetterOrDigit() }.singleOrNull()
            val startsText = before.dropLast(run.length).trimEnd().let { it.isEmpty() || it.last() in ".!?" }
            when {
                run.last().isDigit() || InnerDot.containsMatchIn(run) -> false
                // An address, but "thanks @mike." is a mention.
                run.indexOf('@') > 0 -> false
                // e.g. a.m. p.m. n.b.; a lone capital is more likely "plan A."
                letter != null -> letter !in "eapn" && !(letter == 'E' && startsText)
                else -> true
            }
        }
        else -> run.none { it.isDigit() }
    }
}
