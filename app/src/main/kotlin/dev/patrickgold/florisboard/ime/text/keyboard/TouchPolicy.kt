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

/**
 * Whether a key still held is typed the moment another finger lands. Keys are
 * typed on lifting, so a thumb slow to leave the space bar used to put its
 * space AFTER the next letter: "good morning" -> "goodm orning".
 *
 * Shift and backspace are meant to be held and stay out of it.
 *
 * @param isInUse the finger is already moving the cursor or long-pressing.
 */
internal fun finishesWhenNextFingerLands(code: Int, isCharacter: Boolean, isInUse: Boolean): Boolean =
    isCharacter || (code == KeyCode.SPACE || code == KeyCode.CJK_SPACE) && !isInUse

/** @property row anything that is the same for labels on the same row of keys. */
internal data class FlickLabel(val row: Int, val centerX: Float, val width: Int)

/**
 * The left edge of each of [labels], given best first, or null for one that
 * would cover a better one. All stay between 0 and [maxWidth].
 *
 * @param padding how much of each label's side is empty and may be covered.
 */
internal fun placeFlickLabels(labels: List<FlickLabel>, maxWidth: Int, padding: Int): List<Int?> {
    val lefts = ArrayList<Int?>(labels.size)
    for (label in labels) {
        val left = (label.centerX - label.width / 2f).toInt().coerceIn(0, (maxWidth - label.width).coerceAtLeast(0))
        val isFree = lefts.indices.none { i ->
            val other = lefts[i]
            other != null && labels[i].row == label.row &&
                left + padding < other + labels[i].width - padding && other + padding < left + label.width - padding
        }
        lefts.add(left.takeIf { isFree })
    }
    return lefts
}
