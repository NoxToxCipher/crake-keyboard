/*
 * Copyright (C) 2025 The FlorisBoard Contributors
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

import android.content.Context
import android.view.MotionEvent
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.lib.devtools.flogDebug
import dev.patrickgold.florisboard.lib.util.ViewUtils
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Wrapper class which holds all enums, interfaces and classes for detecting a gesture.
 */
class GlideTypingGesture {
    /**
     * Class which detects swipes based on given [MotionEvent]s. Only supports single-finger swipes
     * and ignores additional pointers provided, if any.
     */
    class Detector(context: Context) {
        private var pointerData: PointerData = PointerData(mutableListOf())
        private val keySize = ViewUtils.px2dp(context.resources.getDimension(R.dimen.key_width))
        private val listeners: ArrayList<Listener> = arrayListOf()
        private var pointerId: Int = -1

        companion object {
            private val SWIPE_GESTURE_KEYS = arrayOf(KeyCode.DELETE, KeyCode.SHIFT, KeyCode.SPACE, KeyCode.CJK_SPACE)

            /**
             * A glide must clearly LEAVE its starting key before it counts.
             * MEASURED, not chosen: captured tap-slides reach 0.63
             * key-widths of travel; the shortest real glide nets ~1.76.
             * 0.85 sits in that gap. The floor guards tiny key sizes;
             * there is deliberately NO ceiling — a ceiling readmits the
             * stray band on tall keys (that exact change shipped twice and
             * caused junk word commits mid-typing both times). Pinned by
             * GlideTriggerSlopTest; lower only with a velocity gate
             * validated on v2 timestamped traces, numbers in the commit.
             */
            internal fun triggerSlopFor(keySizeDp: Float): Float =
                (keySizeDp * 0.85f).coerceAtLeast(24f)

            /**
             * Whether a stroke off a letter key is a word flick, and so must
             * NOT be allowed to become a glide.
             *
             * This is a VETO on gliding: every millimetre and millisecond
             * it covers is one where an upward glide cannot start. It used
             * to be a distance cap alone, and on 2026-09-19 that cap was
             * widened to 2.6 key widths to make hard flicks more reliable,
             * WITHOUT measuring. It made gliding unusable (field report
             * 2026-09-20): the cap became 85.8dp while a keyboard row is
             * 56.9dp, so the opening leg of any glide that runs uphill sat
             * inside the veto and never armed. Replayed over every ordered
             * two-key stroke, 39 of 650 could never start a glide - aq, se,
             * de, fr, gt, hu, ju, ki, lo, za, xs, cd, vf, bg, nh, mj and
             * their neighbours - against 0 before the change.
             *
             * The distance bands of a flick and a glide genuinely overlap,
             * so no cap can separate them. Time can: the veto now applies
             * only while the contact is younger than a flick can be. A
             * flick of any ordinary length still wins, which is what the
             * widened cap was reaching for, and a glide arms as soon as it
             * is older than a flick - long before the word is finished.
             */
            /**
             * How long an upward stroke may still be a word flick. A flick
             * is over almost before it starts: the two live captures took
             * 61ms and 103ms. A glide is a different act of the hand -
             * GlideTypingManager measures real ones at 300-600ms and
             * refuses to commit anything under 110ms. Age separates the two
             * where distance cannot, because their distance bands overlap.
             */
            internal const val FLICK_MAX_AGE_MS = 150L

            internal fun isUpwardFlickStroke(
                dist: Float,
                diffX: Float,
                diffY: Float,
                keySize: Float,
                ageMs: Long,
            ): Boolean =
                ageMs <= FLICK_MAX_AGE_MS &&
                    diffY < -20f &&
                    kotlin.math.abs(diffX) < 0.65f * kotlin.math.abs(diffY) &&
                    dist < keySize * 4f

            /**
             * Whether a finished stroke is a word flick made too slowly for
             * [isUpwardFlickStroke], which had to let it become a glide:
             * short, straight and straight up. Such a stroke crosses two keys
             * at most and as a glide typed a word nobody meant.
             */
            internal fun isLateWordFlick(dxDp: Float, dyDp: Float, pathDp: Float, ageMs: Long): Boolean =
                ageMs <= 300L && dyDp in -85f..-22f &&
                    kotlin.math.abs(dxDp) < 0.25f * kotlin.math.abs(dyDp) &&
                    pathDp <= 1.15f * kotlin.math.hypot(dxDp, dyDp)

            // Bounds the recorded gesture path; matches the manager's cap so
            // a never-lifted pointer cannot grow the buffer without limit.
            private const val MAX_GESTURE_POINTS = 4096
        }

        /**
         * Method which evaluates if a given [event] is a gesture.
         *
         * @return whether or not the event was interpreted as part of a gesture.
         */
        fun onTouchEvent(event: MotionEvent, initialKey: TextKey?): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        resetState()
                    }
                    if (pointerId != -1) {
                        // if we already have another pointer, we don't care
                        return false
                    }
                    val pointerIndex = event.actionIndex
                    pointerId = event.getPointerId(pointerIndex)
                    pointerData.positions.add(Position(event.getX(pointerIndex), event.getY(pointerIndex), event.eventTime))
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    val pointerIndex = event.findPointerIndex(pointerId)
                    if (pointerIndex < 0) {
                        return false
                    }

                    for (i in 0..event.historySize) {
                        val pos = when (i) {
                            event.historySize -> Position(event.getX(pointerIndex), event.getY(pointerIndex), event.eventTime)
                            else -> Position(event.getHistoricalX(pointerIndex, i), event.getHistoricalY(pointerIndex, i), event.getHistoricalEventTime(i))
                        }
                        if (pointerData.positions.size < MAX_GESTURE_POINTS) {
                            pointerData.positions.add(pos)
                        }
                        if (pointerData.isActuallyGesture == null) {
                            // evaluate whether is actually a gesture
                            val dist = ViewUtils.px2dp(pointerData.positions[0].dist(pos))
                            // A glide must clearly LEAVE its starting key:
                            // all 10 device-captured junk commits were fast
                            // taps sliding 0.35-0.63 key-widths (measured
                            // 2026-08-27), while the shortest real glide
                            // ("ok", one vertical hop) nets ~1.76. The old
                            // 0.35-key slop, ceiling-capped at 18dp, let
                            // every sloppy tap become a word commit. 0.85
                            // key-widths sits in the measured gap; no
                            // ceiling, or tall keys reintroduce the leak.
                            // RESTORED 2026-08-28: a merge reduced this to
                            // 0.45 capped at 20dp, which readmits the
                            // measured stray band (tap-slides reach 0.63
                            // key-widths; the shortest real glide is ~1.76).
                            // If a lower trigger is wanted, land a velocity
                            // gate validated on v2 timestamped traces FIRST,
                            // then lower this with measurements in the
                            // commit message.
                            val triggerSlop = triggerSlopFor(keySize)
                            val diffX = pos.x - pointerData.positions[0].x
                            val diffY = pos.y - pointerData.positions[0].y
                            val strokeAgeMs = pos.timestamp - pointerData.positions[0].timestamp
                            val isUpwardFlick =
                                isUpwardFlickStroke(dist, diffX, diffY, keySize, strokeAgeMs)
                            // Glide may only START from a real character key:
                            // a null initial key (missed tap near delete) or
                            // a functional key must never grow into a glide —
                            // that coupling made backward delete-word swipes
                            // type letters (field report 2026-08-27).
                            val isCharacterStart = (initialKey?.computedData?.code ?: 0) >
                                dev.patrickgold.florisboard.ime.text.key.KeyCode.SPACE
                            if (dist > triggerSlop && isCharacterStart && (initialKey?.computedData?.code !in SWIPE_GESTURE_KEYS) && !isUpwardFlick) {
                                pointerData.isActuallyGesture = true
                                // Let listener know all those points need to be added without slice allocations.
                                for (pIdx in 0 until pointerData.positions.size - 1) {
                                    val point = pointerData.positions[pIdx]
                                    for (lIdx in 0 until listeners.size) {
                                        listeners[lIdx].onGlideAddPoint(point)
                                    }
                                }
                            }
                        }

                        if (pointerData.isActuallyGesture == true) {
                            val lastPoint = pointerData.positions.last()
                            for (lIdx in 0 until listeners.size) {
                                listeners[lIdx].onGlideAddPoint(lastPoint)
                            }
                        }
                    }
                    return pointerData.isActuallyGesture ?: false
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_POINTER_UP -> {
                    val wasGesture = pointerData.isActuallyGesture == true
                    val upPointerIndex = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                        event.actionIndex
                    } else {
                        event.findPointerIndex(pointerId)
                    }
                    if (upPointerIndex >= 0 && event.getPointerId(upPointerIndex) == pointerId) {
                        if (wasGesture) {
                            for (lIdx in 0 until listeners.size) {
                                listeners[lIdx].onGlideComplete(pointerData)
                            }
                        }
                        resetState()
                        return wasGesture
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        resetState()
                    }
                    return false
                }
                MotionEvent.ACTION_CANCEL -> {
                    val wasGesture = pointerData.isActuallyGesture == true
                    if (wasGesture) {
                        listeners.forEach { it.onGlideCancelled() }
                    }
                    resetState()
                    return wasGesture
                }
                else -> return false
            }
        }

        /** Whether the stroke that [event] ends is a slow word flick. See [Companion.isLateWordFlick]. */
        fun isLateWordFlick(event: MotionEvent): Boolean {
            val index = event.findPointerIndex(pointerId)
            val start = pointerData.positions.firstOrNull()
            if (index < 0 || start == null) return false
            val end = Position(event.getX(index), event.getY(index), event.eventTime)
            val path = (pointerData.positions + end).zipWithNext { a, b -> a.dist(b) }.sum()
            return isLateWordFlick(
                dxDp = ViewUtils.px2dp(end.x - start.x),
                dyDp = ViewUtils.px2dp(end.y - start.y),
                pathDp = ViewUtils.px2dp(path),
                ageMs = end.timestamp - start.timestamp,
            )
        }

        fun registerListener(listener: Listener) {
            listeners.add(listener)
        }

        fun unregisterListener(listener: Listener) {
            listeners.remove(listener)
        }

        fun cancel() {
            if (pointerData.isActuallyGesture == true) {
                listeners.forEach { it.onGlideCancelled() }
            }
            resetState()
        }

        private fun resetState() {
            pointerData.apply {
                positions.clear()
                isActuallyGesture = null
            }
            pointerId = -1
        }

        data class PointerData(
            val positions: MutableList<Position>,
            var isActuallyGesture: Boolean? = null,
        )

        data class Position(val x: Float, val y: Float, val timestamp: Long = 0L) {
            fun dist(p2: Position): Float {
                return sqrt((p2.x - x).pow(2) + (p2.y - y).pow(2))
            }
        }
    }

    interface Listener {
        /**
         * Called when a gesture is complete.
         */
        fun onGlideComplete(data: Detector.PointerData) {}

        /**
         * Called when a point is added to a gesture.
         * Will not be called before a series of events is detected as a gesture.
         */
        fun onGlideAddPoint(point: Detector.Position) {}

        /**
         * Called to cancel a gesture.
         */
        fun onGlideCancelled() {}
    }
}
