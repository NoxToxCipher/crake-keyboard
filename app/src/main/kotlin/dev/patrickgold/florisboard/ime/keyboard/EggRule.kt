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

private const val WordEnds = " \n.!,?"
private const val WordStarts = " \n\"'(“‘"

/**
 * Recognises [phrases] once they are finished: "drink" is not "rink", "begging"
 * is not "egg" and "training" does not send a train across the keys.
 *
 * @param endings what counts as an end in itself, without a space after it.
 */
internal class EggRule(private val phrases: List<String>, private val endings: List<String> = emptyList()) {
    /** @param probe from [eggProbe]. */
    fun matches(probe: String): Boolean {
        val tail = endings.firstOrNull { probe.endsWith(it) }?.length
            ?: if (probe.isNotEmpty() && probe.last() in WordEnds) 1 else return false
        return phrases.any { phrase ->
            val start = probe.length - tail - phrase.length
            start >= 0 && probe.startsWith(phrase, start) && (start == 0 || probe[start - 1] in WordStarts)
        }
    }
}

/**
 * The end of [textBefore], lower case, as [EggRule] wants it. A word that landed
 * whole (glided, or tapped in the strip) is finished although no space follows.
 *
 * @param previousLength how long the text was a moment ago, negative if unknown.
 */
internal fun eggProbe(textBefore: String, previousLength: Int): String {
    val landedWhole = previousLength >= 0 && textBefore.length - previousLength >= 2
    return textBefore.takeLast(64).lowercase() + if (landedWhole && textBefore.last().isLetterOrDigit()) " " else ""
}
