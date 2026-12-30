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
import android.util.Log
import dev.patrickgold.florisboard.BuildConfig
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.editorInstance
import dev.patrickgold.florisboard.ime.keyboard.KeyData
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.keyboardManager
import dev.patrickgold.florisboard.nlpManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.florisboard.libnative.FlorisNative

/**
 * Links [GlideTypingGesture.Detector] with the native Safe Rust DTW
 * trajectory-matching engine, which is the single glide classifier.
 */
class GlideTypingManager(private val context: Context) : GlideTypingGesture.Listener {
    companion object {
        private const val MAX_SUGGESTION_COUNT = 8

        // Bounds the accumulated gesture path (roughly 40+ seconds of touch
        // events); points beyond this are dropped, like the retired
        // classifier's own buffer cap.
        private const val MAX_GESTURE_POINTS = 4096
    }

    private val prefs by FlorisPreferenceStore
    private val editorInstance by context.editorInstance()
    private val keyboardManager by context.keyboardManager()
    private val nlpManager by context.nlpManager()

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val gesturePoints = mutableListOf<FlorisNative.GlidePoint>()
    // When the live preview last ran, on the SAME clock the points carry
    // (SystemClock.uptimeMillis, via MotionEvent.eventTime). It used to be
    // seeded from System.currentTimeMillis, which is the wall clock: the
    // gate below then compared time-since-boot against time-since-1970 and
    // never once came out positive, so the word being glided was never
    // previewed at all (field report 2026-09-20, "riddled with errors" -
    // gliding with no feedback). 0 means "nothing previewed on this
    // stroke yet", so the first moved point previews immediately.
    private var lastTime = 0L

    // In-flight preview computation; cancelled whenever a newer preview or
    // the final commit supersedes it, so a slow preview can never overwrite
    // the suggestion bar after the gesture has been committed.
    private var previewJob: Job? = null

    // Geometry last uploaded to the native engine, for skipping identical
    // re-uploads (the layout call site runs on every recomposition).
    private var lastCodes: IntArray? = null
    private var lastChars: String? = null
    private var lastXs: FloatArray? = null
    private var lastYs: FloatArray? = null
    private var lastWidths: FloatArray? = null
    private var lastHeights: FloatArray? = null

    override fun onGlideComplete(data: GlideTypingGesture.Detector.PointerData) {
        previewJob?.cancel()
        lastTime = 0L
        // Snapshot and clear synchronously so a next glide starting before
        // the async match completes can never mix its points into this one.
        val ptsCopy = synchronized(gesturePoints) {
            val copy = gesturePoints.toList()
            gesturePoints.clear()
            copy
        }
        updateSuggestionsAsync(MAX_SUGGESTION_COUNT, true, ptsCopy)
    }

    override fun onGlideCancelled() {
        previewJob?.cancel()
        lastTime = 0L
        synchronized(gesturePoints) { gesturePoints.clear() }
    }

    fun cancelGlide() {
        previewJob?.cancel()
        lastTime = 0L
        synchronized(gesturePoints) { gesturePoints.clear() }
    }

    override fun onGlideAddPoint(point: GlideTypingGesture.Detector.Position) {
        val time = if (point.timestamp > 0L) point.timestamp else android.os.SystemClock.uptimeMillis()
        synchronized(gesturePoints) {
            if (gesturePoints.size < MAX_GESTURE_POINTS) {
                gesturePoints.add(FlorisNative.GlidePoint(point.x, point.y, time))
            }
        }

        if (prefs.glide.showPreview.get() && time - lastTime > prefs.glide.previewRefreshDelay.get()) {
            previewJob?.cancel()
            previewJob = updateSuggestionsAsync(1, false)
            lastTime = time
        }
    }

    /**
     * Change the key layout of the native Rust DTW engine
     */
    fun setLayout(keys: List<TextKey>) {
        if (keys.isNotEmpty()) {
            // Populate Native Safe Rust DTW key geometry
            // ASCII letters only: isLetter() also admits fullwidth Unicode
            // glyphs (device evidence 2026-08-27: bottom-row keys labelled
            // Ｖ and Ｌ entered the glide layout as letters, polluting the
            // key set and the pitch the slip radius derives from).
            val letterKeys = keys.filter {
                val code = (it.data as? KeyData)?.code ?: 0
                (code >= 'a'.code && code <= 'z'.code) || (code >= 'A'.code && code <= 'Z'.code)
            }
            if (letterKeys.isNotEmpty()) {
                val codes = IntArray(letterKeys.size) { (letterKeys[it].data as KeyData).code }
                val chars = buildString { letterKeys.forEach { append((it.data as KeyData).code.toChar()) } }
                val xs = FloatArray(letterKeys.size) { letterKeys[it].visibleBounds.center.x }
                val ys = FloatArray(letterKeys.size) { letterKeys[it].visibleBounds.center.y }
                val widths = FloatArray(letterKeys.size) { letterKeys[it].visibleBounds.width }
                val heights = FloatArray(letterKeys.size) { letterKeys[it].visibleBounds.height }
                // A keyboard that has not been measured yet reports every
                // key at (0,0) with no size. Device evidence 2026-09-21: the
                // FIRST upload after the IME process starts is exactly that,
                // and it reaches the decoder, which then holds a layout where
                // all 26 letters share one point and the key radius is zero.
                // Every glide distance, slip radius and dwell test is derived
                // from that radius, so a stroke landing in the window before
                // the real measurement arrives cannot decode anything. It can
                // only ever replace a good layout with an unusable one, so it
                // is not uploaded: the engine keeps what it had.
                if (widths.all { it <= 0f } || heights.all { it <= 0f }) {
                    return
                }
                // Identical geometry means the engine already has this exact
                // layout: skip the JNI upload and the NLP write-lock it takes.
                val geometryUnchanged = codes.contentEquals(lastCodes) &&
                    chars == lastChars &&
                    xs.contentEquals(lastXs) &&
                    ys.contentEquals(lastYs) &&
                    widths.contentEquals(lastWidths) &&
                    heights.contentEquals(lastHeights)
                if (geometryUnchanged) {
                    return
                }
                lastCodes = codes
                lastChars = chars
                lastXs = xs
                lastYs = ys
                lastWidths = widths
                lastHeights = heights
                FlorisNative.glideSetLayout(codes, chars, xs, ys, widths, heights)
                // Debug builds narrate the layout so a captured trace can be
                // replayed against the exact geometry it was drawn on.
                if (BuildConfig.DEBUG) {
                    val desc = buildString {
                        for (i in letterKeys.indices) {
                            if (i > 0) append(',')
                            append(chars[i]).append(':')
                            append(xs[i].toInt()).append(':').append(ys[i].toInt()).append(':')
                            append(widths[i].toInt()).append(':').append(heights[i].toInt())
                        }
                    }
                    Log.i("CrakeGlideTrace", "layout $desc")
                }
            }
        }
    }

    /**
     * Asks native Rust DTW engine for suggestions and then passes that on to the smartbar.
     * Also commits the most confident suggestion if [commit] is set. All happens on an async executor.
     * NB: only fetches [MAX_SUGGESTION_COUNT] suggestions.
     *
     * @param callback Called when this function completes. Takes a boolean, which indicates if suggestions
     * were successfully set.
     */
    private fun updateSuggestionsAsync(
        maxSuggestionsToShow: Int,
        commit: Boolean,
        points: List<FlorisNative.GlidePoint>? = null,
        callback: (Boolean) -> Unit = {},
    ): Job {
        return scope.launch(Dispatchers.Default) {
            val pts = points ?: synchronized(gesturePoints) { gesturePoints.toList() }
            var prevWordForTrace = ""
            val nativeSuggestions = if (FlorisNative.isAvailable() && pts.size >= 2) {
                // Previous committed word, so the native matcher can blend
                // sentence context (bigram LM) into gesture scoring.
                val prevWord = editorInstance.activeContent.textBeforeSelection
                    .trimEnd()
                    .takeLastWhile { it.isLetter() || it == '\'' }
                prevWordForTrace = prevWord
                FlorisNative.glideMatch(pts, MAX_SUGGESTION_COUNT, prevWord)
            } else {
                FlorisNative.GlideResult(emptyList(), false)
            }

            // A native display-only set (no solid word anywhere - the
            // stray-flick guard) shows suggestions but commits nothing.
            // Duration gate on top: field flicks travel 4-6 key-widths in
            // 61-103ms (~70 kw/s — physically impossible for a thumb
            // glide; real glides run 300-600ms). Distance triggers cannot
            // catch them; the clock can. Under 150ms nothing commits.
            val strokeDurationMs = if (pts.size >= 2) {
                pts.last().timestamp - pts.first().timestamp
            } else 0L
            val commitSafe = nativeSuggestions.commitSafe &&
                (!commit || strokeDurationMs >= 110L)
            val suggestions = nativeSuggestions.words

            withContext(Dispatchers.Main) {
                // The top candidate is hidden from the bar only when it is
                // actually being committed; a commit blocked by the
                // stray-flick guard keeps all candidates visible.
                val firstShownIndex = if (commit && commitSafe && suggestions.isNotEmpty()) 1 else 0
                val committed = if (firstShownIndex == 1) keyboardManager.fixCase(suggestions.first()) else null
                val suggestionList = buildList {
                    suggestions.subList(
                        firstShownIndex,
                        maxSuggestionsToShow.coerceAtMost(suggestions.size).coerceAtLeast(firstShownIndex)
                    ).map { keyboardManager.fixCase(it) }.forEach {
                        // Tapping one swaps it for the word just glided, and nothing in front of
                        // that. With no word typed there is nothing to swap, only one to add.
                        add(WordSuggestionCandidate(it, confidence = 1.0, replacesText = committed ?: ""))
                    }
                }

                nlpManager.suggestDirectly(suggestionList)
                if (commit && commitSafe && suggestions.isNotEmpty()) {
                    // Debug builds capture the committed stroke: the real
                    // thumb traces the synthetic eval cannot imagine, turned
                    // into replayable specimens (adb logcat -s CrakeGlideTrace).
                    // Never in incognito - typed content stays unlogged there.
                    if (BuildConfig.DEBUG && prefs.devtools.flightRecorderEnabled.get() &&
                        !keyboardManager.activeState.isIncognitoMode
                    ) {
                        val top = suggestions.take(3).joinToString(",")
                        val startT = pts.firstOrNull()?.timestamp ?: 0L
                        pts.chunked(150).forEachIndexed { ci, chunk ->
                            val line = chunk.joinToString(";") {
                                val relT = if (it.timestamp > 0L) (it.timestamp - startT).coerceAtLeast(0) else 0L
                                "${it.x.toInt()}:${it.y.toInt()}:$relT"
                            }
                            Log.i("CrakeGlideTrace", "pts $ci $line")
                        }
                        Log.i(
                            "CrakeGlideTrace",
                            "commit prev=\"$prevWordForTrace\" top=$top n=${pts.size}"
                        )
                    }
                    var pathDistPx = 0.0f
                    var inflections = 0
                    for (i in 0 until pts.size - 1) {
                        val dx = pts[i + 1].x - pts[i].x
                        val dy = pts[i + 1].y - pts[i].y
                        pathDistPx += kotlin.math.sqrt(dx * dx + dy * dy)
                        if (i >= 1 && i < pts.size - 1) {
                            val p0 = pts[i - 1]
                            val p1 = pts[i]
                            val p2 = pts[i + 1]
                            val v1x = p1.x - p0.x
                            val v1y = p1.y - p0.y
                            val v2x = p2.x - p1.x
                            val v2y = p2.y - p1.y
                            val dot = v1x * v2x + v1y * v2y
                            val mag1 = kotlin.math.sqrt(v1x * v1x + v1y * v1y)
                            val mag2 = kotlin.math.sqrt(v2x * v2x + v2y * v2y)
                            if (mag1 > 1f && mag2 > 1f) {
                                val cosTheta = (dot / (mag1 * mag2)).coerceIn(-1.0f, 1.0f)
                                if (cosTheta < 0.707f) { // Turn angle > 45 degrees
                                    inflections++
                                }
                            }
                        }
                    }
                    val density = context.resources.displayMetrics.density
                    val distanceDp = (pathDistPx / density).coerceAtLeast(0f)
                    val velocityDpPerSec = if (strokeDurationMs > 0L) (distanceDp / strokeDurationMs) * 1000f else 0.0f
                    val curvatureScore = if (distanceDp > 0f) (inflections * 100f / distanceDp) else 0.0f

                    dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.logGlideStroke(
                        pointCount = pts.size,
                        durationMs = strokeDurationMs,
                        chosenWord = suggestions.firstOrNull(),
                        topCandidates = suggestions,
                        distanceDp = distanceDp,
                        velocityDpPerSec = velocityDpPerSec,
                        inflectionCount = inflections,
                        curvatureScore = curvatureScore,
                        contextBefore = prevWordForTrace,
                        keyVariation = keyboardManager.activeState.keyVariation,
                        packageName = editorInstance.activeInfo.packageName,
                    )
                    nlpManager.holdGlideAlternatives(committed.orEmpty(), suggestionList)
                    keyboardManager.commitGesture(suggestions.first())
                }
                callback.invoke(true)
            }
        }
    }
}
