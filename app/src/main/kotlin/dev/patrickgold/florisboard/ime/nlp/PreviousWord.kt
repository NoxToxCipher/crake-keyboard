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

/** Stands for "in the middle of a sentence, but not after a word". */
private const val MidSentence = ","

/**
 * The word that what comes next should be predicted from, given everything
 * before it. Empty at the start of a sentence, [MidSentence] after a comma, a
 * number or an emoji: the engine answers an empty word with "I / The / How".
 *
 * The strip, the words on the keys and the touch handler must all ask through
 * here. The touch handler only looks up what the keys asked for, by this word.
 */
internal fun previousWord(before: CharSequence): String {
    val text = before.trimEnd()
    if (text.isEmpty() || before.subSequence(text.length, before.length).contains('\n')) return ""
    val word = text.takeLastWhile { it.isLetter() || it in Apostrophes }
        .map { if (it in Apostrophes) '\'' else it }.joinToString("").trim('\'')
    if (word.isNotEmpty()) return word
    // The mark that ends a sentence may stand inside a closing quote or bracket.
    val last = text.trimEnd { it in ClosingMarks }.lastOrNull()
    return if (last == null || last in ".!?…") "" else MidSentence
}

private const val Apostrophes = "'’‘´`"
private const val ClosingMarks = "\"'”’)]»"
