/*
 * Copyright (C) 2021-2025 The FlorisBoard Contributors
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

import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import dev.patrickgold.florisboard.FlorisImeService
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.app.island.DynamicIslandManager
import dev.patrickgold.florisboard.app.island.IslandNotification
import dev.patrickgold.florisboard.app.island.IslandPriority
import dev.patrickgold.florisboard.appContext
import dev.patrickgold.florisboard.clipboardManager
import dev.patrickgold.florisboard.editorInstance
import dev.patrickgold.florisboard.extensionManager
import dev.patrickgold.florisboard.ime.ImeUiMode
import dev.patrickgold.florisboard.ime.core.DisplayLanguageNamesIn
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.core.SubtypePreset
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.FlorisEditorInfo
import dev.patrickgold.florisboard.ime.editor.ImeOptions
import dev.patrickgold.florisboard.ime.editor.InputAttributes
import dev.patrickgold.florisboard.ime.editor.OperationUnit
import dev.patrickgold.florisboard.ime.editor.needsSpaceBefore
import dev.patrickgold.florisboard.ime.input.CapitalizationBehavior
import dev.patrickgold.florisboard.ime.input.InputEventDispatcher
import dev.patrickgold.florisboard.ime.input.InputKeyEventReceiver
import dev.patrickgold.florisboard.ime.input.InputShiftState
import dev.patrickgold.florisboard.ime.nlp.ClipboardSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.PunctuationRule
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.popup.PopupMappingComponent
import dev.patrickgold.florisboard.ime.text.composing.Composer
import dev.patrickgold.florisboard.ime.text.gestures.SwipeAction
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import dev.patrickgold.florisboard.ime.text.key.KeyType
import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import dev.patrickgold.florisboard.ime.text.key.UtilityKeyAction
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyData
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyboardCache
import dev.patrickgold.florisboard.lib.devtools.LogTopic
import dev.patrickgold.florisboard.lib.devtools.flogError
import dev.patrickgold.florisboard.lib.ext.ExtensionComponentName
import dev.patrickgold.florisboard.lib.titlecase
import dev.patrickgold.florisboard.lib.uppercase
import dev.patrickgold.florisboard.lib.util.InputMethodUtils
import dev.patrickgold.florisboard.nlpManager
import dev.patrickgold.florisboard.subtypeManager
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.florisboard.lib.android.AndroidKeyguardManager
import org.florisboard.lib.android.showLongToast
import org.florisboard.lib.android.showShortToast
import org.florisboard.lib.android.systemService
import org.florisboard.lib.kotlin.collectIn
import org.florisboard.lib.kotlin.collectLatestIn

private val DoubleSpacePeriodMatcher = """([^.!?,;:\s]\s)""".toRegex()
// Characters that mark the token before the cursor as a URL, email address,
// handle, path, code or compound rather than a word (hunt 2026-09-18,
// finding 18). See KeyboardManager.terminatorAutoCommitCandidate.
private const val AutoCommitBlockingChars = ".:/@-_&+#"
// Keys that end a word and so may fire auto-commit on it (review
// 2026-09-18: a closing quote or bracket after a typo used to commit the
// typo raw, and the following space could no longer judge it).
private const val WordTerminatorChars = ".,?!;)]}\""
// Precompiled once: this was being `Regex(...)`-compiled on almost every
// keystroke inside reevaluateInputShiftState (the cheap endsWith checks
// short-circuit past it only at sentence ends).
// Exact equivalent of `".*[.?!]\s+$".matches(s)` (Kotlin Regex full-match) without the
// greedy-`.*` backtracking over the whole 256-char buffer. Java-regex semantics preserved:
// `\s` includes \n/\r, but `.` (the prefix) does not cross a line terminator, so the string
// matches iff its last non-whitespace char is [.?!], it has >=1 trailing whitespace, and no
// line terminator precedes that char. Proven identical over 6M cases (NlpItem4Oracle.java).
private fun endsWithSentenceTerminator(s: String): Boolean {
    var i = s.length - 1
    if (i < 0 || !isSentenceWhitespace(s[i])) return false
    while (i >= 0 && isSentenceWhitespace(s[i])) i--
    if (i < 0) return false
    val c = s[i]
    if (c != '.' && c != '?' && c != '!') return false
    for (j in 0 until i) {
        val ch = s[j]
        if (ch == '\n' || ch == '\r' || ch == '\u0085' || ch == '\u2028' || ch == '\u2029') return false
    }
    return true
}
private val NoSentenceVariations = setOf(
    InputAttributes.Variation.PASSWORD,
    InputAttributes.Variation.VISIBLE_PASSWORD,
    InputAttributes.Variation.WEB_PASSWORD,
    InputAttributes.Variation.URI,
    InputAttributes.Variation.EMAIL_ADDRESS,
    InputAttributes.Variation.WEB_EMAIL_ADDRESS,
    InputAttributes.Variation.FILTER,
)

/**
 * Whether the keyboard may start a sentence with a capital of its own accord.
 * Passwords and addresses hold no sentences, and when the text is not known
 * there is no telling where one starts. The field can still ask for capitals.
 */
internal fun allowsSentenceCapital(field: InputAttributes, isTextKnown: Boolean): Boolean =
    isTextKnown && field.type == InputAttributes.Type.TEXT && field.variation !in NoSentenceVariations

private fun isSentenceWhitespace(c: Char): Boolean =
    c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

class KeyboardManager(context: Context) : InputKeyEventReceiver {
    private val prefs by FlorisPreferenceStore
    private val appContext by context.appContext()
    private val clipboardManager by context.clipboardManager()
    private val editorInstance by context.editorInstance()
    private val extensionManager by context.extensionManager()
    private val nlpManager by context.nlpManager()
    private val subtypeManager by context.subtypeManager()

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val layoutManager = LayoutManager(context)
    private val keyboardCache = TextKeyboardCache()

    val resources = KeyboardManagerResources()
    val activeState = ObservableKeyboardState.new()
    var smartbarVisibleDynamicActionsCount by mutableIntStateOf(0)
    private var lastToastReference = WeakReference<Toast>(null)

    private val activeEvaluatorGuard = Mutex(locked = false)
    private var activeEvaluatorVersion = AtomicInteger(0)
    val activeEvaluator: StateFlow<ComputingEvaluator>
        field = MutableStateFlow<ComputingEvaluator>(DefaultComputingEvaluator)
    val activeSmartbarEvaluator: StateFlow<ComputingEvaluator>
        field = MutableStateFlow<ComputingEvaluator>(DefaultComputingEvaluator)
    val lastCharactersEvaluator: StateFlow<ComputingEvaluator>
        field = MutableStateFlow<ComputingEvaluator>(DefaultComputingEvaluator)

    val inputEventDispatcher = InputEventDispatcher.new(
        repeatableKeyCodes = intArrayOf(
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.DELETE,
            KeyCode.FORWARD_DELETE,
            KeyCode.UNDO,
            KeyCode.REDO,
        )
    ).also { it.keyEventReceiver = this }

    init {
        scope.launch(Dispatchers.Main.immediate) {
            resources.anyChangedVersion.collectIn(scope) {
                updateActiveEvaluators {
                    keyboardCache.clear()
                }
            }
            prefs.keyboard.numberRow.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators {
                    keyboardCache.clear(KeyboardMode.CHARACTERS)
                }
            }
            prefs.keyboard.hintedNumberRowEnabled.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            prefs.keyboard.hintedSymbolsEnabled.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            prefs.keyboard.utilityKeyEnabled.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            prefs.keyboard.utilityKeyAction.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            activeState.collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            subtypeManager.subtypesFlow.collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            subtypeManager.activeSubtypeFlow.collectLatestIn(scope) {
                reevaluateInputShiftState()
                updateActiveEvaluators()
                editorInstance.refreshComposing()
                resetSuggestions(editorInstance.activeContent)
            }
            clipboardManager.primaryClipFlow.collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            editorInstance.newestContentFlow.collectIn(scope) { content ->
                resetSuggestions(content, unlessLookingUp = true)
            }
            prefs.devtools.enabled.asFlow().collectLatestIn(scope) {
                reevaluateDebugFlags()
            }
            prefs.devtools.showDragAndDropHelpers.asFlow().collectLatestIn(scope) {
                reevaluateDebugFlags()
            }
        }
    }

    fun updateActiveEvaluators(action: () -> Unit = { }) = scope.launch {
        activeEvaluatorGuard.withLock {
            action()
            val editorInfo = editorInstance.activeInfo
            val state = activeState.snapshot()
            val subtype = subtypeManager.activeSubtype
            val mode = state.keyboardMode
            // We need to reset the snapshot input shift state for non-character layouts, because the shift mechanic
            // only makes sense for the character layouts.
            if (mode != KeyboardMode.CHARACTERS) {
                state.inputShiftState = InputShiftState.UNSHIFTED
            }
            val computedKeyboard = keyboardCache.getOrElseAsync(mode, subtype) {
                layoutManager.computeKeyboardAsync(
                    keyboardMode = mode,
                    subtype = subtype,
                ).await()
            }
            val computingEvaluator = ComputingEvaluatorImpl(
                version = activeEvaluatorVersion.getAndAdd(1),
                keyboard = computedKeyboard,
                editorInfo = editorInfo,
                state = state,
                subtype = subtype,
            )
            for (key in computedKeyboard.keys()) {
                key.compute(computingEvaluator)
                key.computeLabelsAndDrawables(computingEvaluator)
            }
            activeEvaluator.value = computingEvaluator
            activeSmartbarEvaluator.value = computingEvaluator.asSmartbarQuickActionsEvaluator()
            if (computedKeyboard.mode == KeyboardMode.CHARACTERS) {
                lastCharactersEvaluator.value = computingEvaluator
            }
        }
    }

    fun reevaluateInputShiftState() {
        if (activeState.inputShiftState != InputShiftState.CAPS_LOCK && !inputEventDispatcher.isPressed(KeyCode.SHIFT)) {
            val content = editorInstance.activeContent
            val textBefore = content.textBeforeSelection
            val isSentenceStart = allowsSentenceCapital(editorInstance.activeInfo.inputAttributes, content.selection.isValid) &&
                (textBefore.isEmpty() ||
                textBefore.endsWith(". ") || textBefore.endsWith("? ") || textBefore.endsWith("! ") ||
                textBefore.endsWith(".\n") || textBefore.endsWith("?\n") || textBefore.endsWith("!\n") ||
                textBefore.endsWith("\n") ||
                endsWithSentenceTerminator(textBefore))

            val shift = prefs.correction.autoCapitalization.get()
                && subtypeManager.activeSubtype.primaryLocale.supportsCapitalization
                && (editorInstance.activeCursorCapsMode != InputAttributes.CapsMode.NONE || isSentenceStart)
            activeState.inputShiftState = when {
                shift -> InputShiftState.SHIFTED_AUTOMATIC
                else -> InputShiftState.UNSHIFTED
            }
        }
    }

    fun resetSuggestions(content: EditorContent, unlessLookingUp: Boolean = false) {
        if (!(activeState.isComposingEnabled || nlpManager.isSuggestionOn())) {
            nlpManager.clearSuggestions()
            return
        }
        if (unlessLookingUp) {
            nlpManager.suggestUnlessLookingUp(subtypeManager.activeSubtype, content)
        } else {
            nlpManager.suggest(subtypeManager.activeSubtype, content)
        }
    }

    /**
     * @return If the language switch should be shown.
     */
    fun shouldShowLanguageSwitch(): Boolean {
        return subtypeManager.subtypes.size > 1
    }

    fun executeSwipeAction(swipeAction: SwipeAction) {
        val keyData = when (swipeAction) {
            SwipeAction.CYCLE_TO_PREVIOUS_KEYBOARD_MODE -> when (activeState.keyboardMode) {
                KeyboardMode.CHARACTERS -> TextKeyData.VIEW_NUMERIC_ADVANCED
                KeyboardMode.NUMERIC_ADVANCED -> TextKeyData.VIEW_SYMBOLS2
                KeyboardMode.SYMBOLS2 -> TextKeyData.VIEW_SYMBOLS
                else -> TextKeyData.VIEW_CHARACTERS
            }
            SwipeAction.CYCLE_TO_NEXT_KEYBOARD_MODE -> when (activeState.keyboardMode) {
                KeyboardMode.CHARACTERS -> TextKeyData.VIEW_SYMBOLS
                KeyboardMode.SYMBOLS -> TextKeyData.VIEW_SYMBOLS2
                KeyboardMode.SYMBOLS2 -> TextKeyData.VIEW_NUMERIC_ADVANCED
                else -> TextKeyData.VIEW_CHARACTERS
            }
            SwipeAction.DELETE_WORD -> TextKeyData.DELETE_WORD
            SwipeAction.HIDE_KEYBOARD -> TextKeyData.IME_HIDE_UI
            SwipeAction.INSERT_SPACE -> TextKeyData.SPACE
            SwipeAction.MOVE_CURSOR_DOWN -> TextKeyData.ARROW_DOWN
            SwipeAction.MOVE_CURSOR_UP -> TextKeyData.ARROW_UP
            SwipeAction.MOVE_CURSOR_LEFT -> TextKeyData.ARROW_LEFT
            SwipeAction.MOVE_CURSOR_RIGHT -> TextKeyData.ARROW_RIGHT
            SwipeAction.MOVE_CURSOR_START_OF_LINE -> TextKeyData.MOVE_START_OF_LINE
            SwipeAction.MOVE_CURSOR_END_OF_LINE -> TextKeyData.MOVE_END_OF_LINE
            SwipeAction.MOVE_CURSOR_START_OF_PAGE -> TextKeyData.MOVE_START_OF_PAGE
            SwipeAction.MOVE_CURSOR_END_OF_PAGE -> TextKeyData.MOVE_END_OF_PAGE
            SwipeAction.SHIFT -> TextKeyData.SHIFT
            SwipeAction.REDO -> TextKeyData.REDO
            SwipeAction.UNDO -> TextKeyData.UNDO
            SwipeAction.SHOW_INPUT_METHOD_PICKER -> TextKeyData.SYSTEM_INPUT_METHOD_PICKER
            SwipeAction.SHOW_SUBTYPE_PICKER -> TextKeyData.SHOW_SUBTYPE_PICKER
            SwipeAction.SWITCH_TO_CLIPBOARD_CONTEXT -> TextKeyData.IME_UI_MODE_CLIPBOARD
            SwipeAction.SWITCH_TO_MEDIA_CONTEXT -> TextKeyData.IME_UI_MODE_MEDIA
            SwipeAction.SWITCH_TO_PREV_SUBTYPE -> TextKeyData.IME_PREV_SUBTYPE
            SwipeAction.SWITCH_TO_NEXT_SUBTYPE -> TextKeyData.IME_NEXT_SUBTYPE
            SwipeAction.SWITCH_TO_PREV_KEYBOARD -> TextKeyData.SYSTEM_PREV_INPUT_METHOD
            SwipeAction.TOGGLE_SMARTBAR_VISIBILITY -> TextKeyData.TOGGLE_SMARTBAR_VISIBILITY
            SwipeAction.TOGGLE_COMPACT_LAYOUT -> TextKeyData.TOGGLE_COMPACT_LAYOUT
            else -> null
        }
        if (keyData != null) {
            inputEventDispatcher.sendDownUp(keyData)
        }
    }

    /**
     * @param isAutoCommit true when the engine picked [candidate] on
     *   space/punctuation. The commit still counts as accepted, but it is
     *   never learned as a correction the user made (see TokenRewindTracker).
     */
    fun commitCandidate(
        candidate: SuggestionCandidate,
        withSpace: Boolean = false,
        slotIndex: Int? = null,
        isAutoCommit: Boolean = false,
    ) {
        // In incognito mode nothing may be learned from what the user types:
        // word acceptance feeds the native trie and emoji acceptance persists
        // usage history, so both are skipped. Clipboard candidates still
        // notify — their callback only dismisses the chip (transient state,
        // no record survives the session).
        // Only a word the USER chose teaches (vocabulary, personal bigram,
        // revert-then-accept correction). The engine's own auto-commit is
        // not the user's phrasing, and learning it fed every wrong guess
        // back as evidence (review 2026-09-13).
        // A password field teaches nothing either: a passphrase completed from
        // the strip came back later as the next word in an ordinary message.
        val mayLearn = !activeState.isIncognitoMode && activeState.keyVariation != KeyVariation.PASSWORD
        if (!isAutoCommit && (mayLearn || candidate is ClipboardSuggestionCandidate)) {
            scope.launch {
                candidate.sourceProvider?.notifySuggestionAccepted(subtypeManager.activeSubtype, candidate)
            }
        }
        // Flight-recorder bookkeeping only. logSuggestionPicked/logWordCommitted
        // no-op when the recorder is disabled (default), but Kotlin evaluates
        // every argument first — including two 256-char activeContent substrings.
        // Guard the whole block up front, the same way handleSpace does.
        if (prefs.devtools.flightRecorderEnabled.get()) {
            val rawBefore = editorInstance.activeContent.textBeforeSelection.takeLastWhile { !it.isWhitespace() }
            val committedText = candidate.text.toString()
            val isAutocorrect = rawBefore.isNotBlank() && rawBefore != committedText
            val allCands = nlpManager.activeCandidates.map { it.text.toString() }
            val now = System.currentTimeMillis()
            val presentedTime = nlpManager.candidatesPresentedTime
            val dwellMs = if (presentedTime > 0L) (now - presentedTime).coerceIn(0L, 30000L) else null
            val effSlot = slotIndex ?: nlpManager.activeCandidates.indexOfFirst { it.text == candidate.text }.takeIf { it >= 0 }

            dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.logSuggestionPicked(
                rawPrefix = rawBefore,
                selectedWord = committedText,
                allCandidates = allCands,
                mode = dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.InputMode.TYPING,
                slotIndex = effSlot,
                stripDwellMs = dwellMs,
                totalCandidates = allCands.size,
                isFlickPrediction = false,
                contextBefore = editorInstance.activeContent.textBeforeSelection,
                keyVariation = activeState.keyVariation,
                packageName = editorInstance.activeInfo.packageName,
            )

            dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.logWordCommitted(
                rawInput = rawBefore,
                committedWord = committedText,
                mode = dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.InputMode.TYPING,
                topCandidates = allCands,
                isAutocorrected = isAutocorrect,
                isKnownWord = true,
                contextBefore = editorInstance.activeContent.textBeforeSelection,
                keyVariation = activeState.keyVariation,
                packageName = editorInstance.activeInfo.packageName,
            )
        }
        when (candidate) {
            is ClipboardSuggestionCandidate -> editorInstance.commitClipboardItem(candidate.clipboardItem)
            else -> {
                editorInstance.commitCompletion(candidate, isAutoCommit = isAutoCommit)
                val content = editorInstance.activeContent
                if (withSpace && needsSpaceBefore(content.textAfterSelection, content.textBeforeSelection)) {
                    editorInstance.commitAutoSpace()
                }
            }
        }
    }

    fun commitFlickPrediction(word: String) {
        val fixed = fixCase(word)
        dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.logSuggestionPicked(
            rawPrefix = "",
            selectedWord = fixed,
            allCandidates = listOf(fixed),
            mode = dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.InputMode.TYPING,
            slotIndex = 0,
            stripDwellMs = null,
            totalCandidates = 1,
            isFlickPrediction = true,
            contextBefore = editorInstance.activeContent.textBeforeSelection,
            keyVariation = activeState.keyVariation,
            packageName = editorInstance.activeInfo.packageName,
        )
        editorInstance.commitFlickPrediction(fixed)
    }

    fun commitGesture(word: String) {
        editorInstance.commitGesture(fixCase(word))
        if (activeState.inputShiftState != InputShiftState.CAPS_LOCK && !inputEventDispatcher.isPressed(KeyCode.SHIFT)) {
            activeState.inputShiftState = InputShiftState.UNSHIFTED
        }
    }

    /**
     * Changes a word to the current case.
     * eg if [KeyboardState.isUppercase] is true, abc -> ABC
     *    if [caps]     is true, abc -> Abc
     *    otherwise            , abc -> abc
     */
    fun fixCase(word: String): String {
        return when(activeState.inputShiftState) {
            InputShiftState.CAPS_LOCK -> {
                word.uppercase(subtypeManager.activeSubtype.primaryLocale)
            }
            InputShiftState.SHIFTED_MANUAL, InputShiftState.SHIFTED_AUTOMATIC -> {
                word.titlecase(subtypeManager.activeSubtype.primaryLocale)
            }
            else -> word
        }
    }

    /**
     * Handles [KeyCode] arrow and move events, behaves differently depending on text selection.
     */
    fun handleArrow(code: Int, count: Int = 1) = editorInstance.apply {
        val isShiftPressed = activeState.isManualSelectionMode || inputEventDispatcher.isPressed(KeyCode.SHIFT)
        val content = activeContent
        val selection = content.selection
        when (code) {
            KeyCode.ARROW_LEFT -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = true
                    activeState.isManualSelectionModeEnd = false
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT, meta(shift = isShiftPressed), count)
            }
            KeyCode.ARROW_RIGHT -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = false
                    activeState.isManualSelectionModeEnd = true
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT, meta(shift = isShiftPressed), count)
            }
            KeyCode.ARROW_UP -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = true
                    activeState.isManualSelectionModeEnd = false
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_UP, meta(shift = isShiftPressed), count)
            }
            KeyCode.ARROW_DOWN -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = false
                    activeState.isManualSelectionModeEnd = true
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN, meta(shift = isShiftPressed), count)
            }
            KeyCode.MOVE_START_OF_PAGE -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = true
                    activeState.isManualSelectionModeEnd = false
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_UP, meta(alt = true, shift = isShiftPressed), count)
            }
            KeyCode.MOVE_END_OF_PAGE -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = false
                    activeState.isManualSelectionModeEnd = true
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN, meta(alt = true, shift = isShiftPressed), count)
            }
            KeyCode.MOVE_START_OF_LINE -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = true
                    activeState.isManualSelectionModeEnd = false
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT, meta(alt = true, shift = isShiftPressed), count)
            }
            KeyCode.MOVE_END_OF_LINE -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = false
                    activeState.isManualSelectionModeEnd = true
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT, meta(alt = true, shift = isShiftPressed), count)
            }
        }
    }

    /**
     * Handles a [KeyCode.CLIPBOARD_SELECT] event.
     */
    private fun handleClipboardSelect() {
        val activeSelection = editorInstance.activeContent.selection
        activeState.isManualSelectionMode = if (activeSelection.isSelectionMode) {
            if (activeState.isManualSelectionMode && activeState.isManualSelectionModeStart) {
                editorInstance.setSelection(activeSelection.start, activeSelection.start)
            } else {
                editorInstance.setSelection(activeSelection.end, activeSelection.end)
            }
            false
        } else {
            !activeState.isManualSelectionMode
        }
    }

    /**
     * Handles a [KeyCode.DELETE] event.
     */
    private fun handleBackwardDelete(unit: OperationUnit) {
        if (inputEventDispatcher.isPressed(KeyCode.SHIFT)) {
            return handleForwardDelete(unit)
        }
        activeState.batchEdit {
            it.isManualSelectionMode = false
            it.isManualSelectionModeStart = false
            it.isManualSelectionModeEnd = false
        }
        // One CHARACTER backspace right after an auto-correction puts back
        // what was typed instead of eating the correction one letter at a
        // time. A word-unit delete means "get rid of it" and deletes as
        // before. Nothing is learned yet: that waits until the person keeps
        // the word (terminatorAutoCommitCandidate), because a stray backspace
        // must not teach the keyboard a typo.
        if (unit == OperationUnit.CHARACTERS && editorInstance.takeBackAutocorrect()) return
        // Recorder-only; auto-repeats at key-repeat rate. Guard before building
        // the two 256-char activeContent substrings (see commitCandidate).
        if (prefs.devtools.flightRecorderEnabled.get()) {
            dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.logBackspaceDelete(
                deletedChar = if (unit == OperationUnit.WORDS) "[WORD]" else "[CHAR]",
                remainingPrefix = editorInstance.activeContent.textBeforeSelection.takeLast(16),
                contextBefore = editorInstance.activeContent.textBeforeSelection,
                keyVariation = activeState.keyVariation,
                packageName = editorInstance.activeInfo.packageName,
            )
        }
        editorInstance.deleteBackwards(unit)
    }

    /**
     * Handles a [KeyCode.FORWARD_DELETE] event.
     */
    private fun handleForwardDelete(unit: OperationUnit) {
        activeState.batchEdit {
            it.isManualSelectionMode = false
            it.isManualSelectionModeStart = false
            it.isManualSelectionModeEnd = false
        }
        editorInstance.deleteForwards(unit)
    }

    /**
     * Handles a [KeyCode.ENTER] event.
     */
    private fun handleEnter() {
        val info = editorInstance.activeInfo
        val isShiftPressed = inputEventDispatcher.isPressed(KeyCode.SHIFT)
        if (editorInstance.tryPerformEnterCommitRaw()) {
            return
        }
        keepsWordTakenBack(isDecisive = true)
        if (info.imeOptions.flagNoEnterAction || info.inputAttributes.flagTextMultiLine && isShiftPressed) {
            editorInstance.performEnter()
        } else {
            when (val action = info.imeOptions.action) {
                ImeOptions.Action.DONE,
                ImeOptions.Action.GO,
                ImeOptions.Action.NEXT,
                ImeOptions.Action.PREVIOUS,
                ImeOptions.Action.SEARCH,
                ImeOptions.Action.SEND -> {
                    editorInstance.performEnterAction(action)
                }
                else -> editorInstance.performEnter()
            }
        }
    }

    /**
     * Handles a [KeyCode.LANGUAGE_SWITCH] event. Also handles if the language switch should cycle
     * FlorisBoard internal or system-wide.
     */
    private fun handleLanguageSwitch() {
        when (prefs.keyboard.utilityKeyAction.get()) {
            UtilityKeyAction.DYNAMIC_SWITCH_LANGUAGE_EMOJIS,
            UtilityKeyAction.SWITCH_LANGUAGE -> subtypeManager.switchToNextSubtype()
            else -> FlorisImeService.switchToNextInputMethod()
        }
    }

    /**
     * Handles a [KeyCode.SHIFT] down event.
     */
    private fun handleShiftDown(data: KeyData) {
        val prefs = prefs.keyboard.capitalizationBehavior
        when (prefs.get()) {
            CapitalizationBehavior.CAPSLOCK_BY_DOUBLE_TAP -> {
                if (inputEventDispatcher.isConsecutiveDown(data)) {
                    activeState.inputShiftState = InputShiftState.CAPS_LOCK
                } else {
                    if (activeState.inputShiftState == InputShiftState.UNSHIFTED) {
                        activeState.inputShiftState = InputShiftState.SHIFTED_MANUAL
                    } else {
                        activeState.inputShiftState = InputShiftState.UNSHIFTED
                    }
                }
            }
            CapitalizationBehavior.CAPSLOCK_BY_CYCLE -> {
                activeState.inputShiftState = when (activeState.inputShiftState) {
                    InputShiftState.UNSHIFTED -> InputShiftState.SHIFTED_MANUAL
                    InputShiftState.SHIFTED_MANUAL -> InputShiftState.CAPS_LOCK
                    InputShiftState.SHIFTED_AUTOMATIC -> InputShiftState.UNSHIFTED
                    InputShiftState.CAPS_LOCK -> InputShiftState.UNSHIFTED
                }
            }
        }
    }

    /**
     * Handles a [KeyCode.SHIFT] up event.
     */
    private fun handleShiftUp(data: KeyData) {
        if (activeState.inputShiftState != InputShiftState.CAPS_LOCK && !inputEventDispatcher.isAnyPressed() &&
            !inputEventDispatcher.isUninterruptedEventSequence(data)) {
            activeState.inputShiftState = InputShiftState.UNSHIFTED
        }
    }

    /**
     * Handles a [KeyCode.CAPS_LOCK] event.
     */
    private fun handleCapsLock() {
        activeState.inputShiftState = InputShiftState.CAPS_LOCK
    }

    /**
     * Handles a [KeyCode.SHIFT] cancel event.
     */
    private fun handleShiftCancel() {
        activeState.inputShiftState = InputShiftState.UNSHIFTED
    }

    /**
     * The auto-commit candidate for a word terminator (space, sentence
     * punctuation, an emoji), or null when the token before the cursor is
     * not a plain word. Hunt 2026-09-18 (finding 18): the engine only ever
     * judges the trailing letter run, so a token carrying a digit or any of
     * `. : / @ - _ & + #` is a URL, email address, handle, path, code or
     * compound still being written, and a URI/email field is that context
     * whatever the token looks like. "https://youtu" + space must not become
     * "https://youth" and "wd" + "4" must not become "we4". Apostrophes are
     * word-internal and stay allowed.
     */
    private fun terminatorAutoCommitCandidate(isDecisive: Boolean = false): SuggestionCandidate? {
        if (keepsWordTakenBack(isDecisive)) return null
        // Never in a URI, email or (visible) password field: "corect horse"
        // must stay the passphrase typed (review 2026-09-18).
        if (activeState.keyVariation == KeyVariation.URI ||
            activeState.keyVariation == KeyVariation.EMAIL_ADDRESS ||
            activeState.keyVariation == KeyVariation.PASSWORD
        ) {
            return null
        }
        val candidate = nlpManager.getAutoCommitCandidate() ?: return null
        // A shortcut or snippet candidate (no judged span) is keyed on the
        // exact whole token, digits and all ("addr2"), and replaces it
        // wholesale; only engine-judged word candidates are unsafe on a
        // non-word token.
        if ((candidate as? WordSuggestionCandidate)?.replacesText == null) return candidate
        val token = editorInstance.activeContent.textBeforeSelection.takeLastWhile { !it.isWhitespace() }
        if (token.isEmpty()) return null
        for (c in token) {
            if (c.isDigit() || c in AutoCommitBlockingChars) return null
        }
        return candidate
    }

    /**
     * Whether the word ending here is one the person took back from
     * autocorrect: they mean it, so it must not be corrected again.
     */
    private fun keepsWordTakenBack(isDecisive: Boolean): Boolean {
        val kept = editorInstance.wordTakenBack(isDecisive) ?: return false
        if (kept.isRefusal && !activeState.isIncognitoMode) {
            scope.launch {
                kept.change.candidate.sourceProvider?.notifyCommitReverted(
                    subtype = subtypeManager.activeSubtype,
                    originalText = kept.change.original.trim(),
                    candidate = kept.change.candidate,
                )
            }
        }
        return kept.endsHere
    }

    /**
     * Handles a hardware [KeyEvent.KEYCODE_SPACE] event. Same as [handleSpace],
     * but skips handling changing to characters keyboard and double space periods.
     */
    fun handleHardwareKeyboardSpace() {
        val candidate = terminatorAutoCommitCandidate(isDecisive = true)
        candidate?.let { commitCandidate(it, isAutoCommit = true) }
        // Skip handling changing to characters keyboard and double space periods
        // TODO: this is whether we commit space after selecting candidate. Should be determined by SuggestionProvider
        if (!subtypeManager.activeSubtype.primaryLocale.supportsAutoSpace &&
                candidate != null) { /* Do nothing */ } else {
            editorInstance.commitText(KeyCode.SPACE.toChar().toString())
        }
        // The word just finished can settle the one before it: "its"
        // shows itself to have been "it is" only when the next word lands.
        editorInstance.applyRetroWordFix()
    }

    /**
     * Handles a [KeyCode.SPACE] event. Also handles the auto-correction of two space taps if
     * enabled by the user.
     */
    private fun handleSpace(data: KeyData) {
        // "ok." and "{tomorrow}" bring their own space. The one the person
        // types out of habit is that space, not a second one.
        if (editorInstance.consumeAutoSpace()) {
            returnToCharactersAfterSpace()
            return
        }
        val candidate = terminatorAutoCommitCandidate(isDecisive = true)
        if (candidate != null) {
            commitCandidate(candidate, isAutoCommit = true)
        } else if (prefs.devtools.flightRecorderEnabled.get()) {
            // All of this exists only to feed the flight recorder, including a
            // synchronous JNI round-trip (predictNextLetterWords) on every
            // space. Skip it entirely unless the recorder is on.
            val wordBefore = editorInstance.activeContent.textBeforeSelection.takeLastWhile { it.isLetter() || it == '\'' }
            if (wordBefore.isNotBlank()) {
                val candidates = nlpManager.activeCandidates.map { it.text.toString() }
                val isKnown = if (org.florisboard.libnative.FlorisNative.isAvailable()) {
                    org.florisboard.libnative.FlorisNative.predictNextLetterWords(wordBefore, "").isNotEmpty() ||
                    candidates.any { it.equals(wordBefore, ignoreCase = true) }
                } else {
                    true
                }
                dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.logWordCommitted(
                    rawInput = wordBefore,
                    committedWord = wordBefore,
                    mode = dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.InputMode.TYPING,
                    topCandidates = candidates,
                    isAutocorrected = false,
                    isKnownWord = isKnown,
                    contextBefore = editorInstance.activeContent.textBeforeSelection,
                    keyVariation = activeState.keyVariation,
                    packageName = editorInstance.activeInfo.packageName,
                )
            }
        }
        returnToCharactersAfterSpace()
        if (prefs.correction.doubleSpacePeriod.get()) {
            // BB10 Double-Tap Space Cadence (550ms window with auto-punctuation suppression)
            if (inputEventDispatcher.isConsecutiveUp(data, customTimeoutMs = 550L)) {
                val text = editorInstance.run { activeContent.getTextBeforeCursor(2) }
                if (text.length == 2 && DoubleSpacePeriodMatcher.matches(text)) {
                    editorInstance.deleteBackwards(OperationUnit.CHARACTERS)
                    editorInstance.commitText(". ")
                    reevaluateInputShiftState()
                    return
                }
            }
        }
        // TODO: this is whether we commit space after selecting candidate. Should be determined by SuggestionProvider
        if (!subtypeManager.activeSubtype.primaryLocale.supportsAutoSpace &&
                candidate != null) { /* Do nothing */ } else {
            editorInstance.commitText(KeyCode.SPACE.toChar().toString())
        }
        // The word just finished can settle the one before it: "its"
        // shows itself to have been "it is" only when the next word lands.
        editorInstance.applyRetroWordFix()
    }

    private fun returnToCharactersAfterSpace() {
        if (!prefs.keyboard.spaceBarSwitchesToCharacters.get()) return
        when (activeState.keyboardMode) {
            KeyboardMode.NUMERIC_ADVANCED,
            KeyboardMode.SYMBOLS,
            KeyboardMode.SYMBOLS2 -> activeState.keyboardMode = KeyboardMode.CHARACTERS
            else -> { /* Do nothing */ }
        }
    }

    /**
     * Handles a [KeyCode.TOGGLE_INCOGNITO_MODE] event.
     */
    private suspend fun handleToggleIncognitoMode() {
        prefs.suggestion.forceIncognitoModeFromDynamic.set(!prefs.suggestion.forceIncognitoModeFromDynamic.get())
        val newState = !activeState.isIncognitoMode
        activeState.isIncognitoMode = newState
        lastToastReference.get()?.cancel()
        lastToastReference = WeakReference(
            if (newState) {
                appContext.showLongToast(
                    R.string.incognito_mode__toast_after_enabled,
                    "app_name" to appContext.getString(R.string.floris_app_name),
                )
            } else {
                appContext.showLongToast(
                    R.string.incognito_mode__toast_after_disabled,
                    "app_name" to appContext.getString(R.string.floris_app_name),
                )
            }
        )
    }

    /**
     * Handles a [KeyCode.TOGGLE_AUTOCORRECT] event.
     */
    private fun handleToggleAutocorrect() {
        lastToastReference.get()?.cancel()
        scope.launch(Dispatchers.Main) {
            val toast = appContext.showLongToast("Autocorrect toggle is a placeholder and not yet implemented")
            lastToastReference = WeakReference(toast)
        }
    }

    private fun crakeToast(msg: String) {
        lastToastReference.get()?.cancel()
        scope.launch(Dispatchers.Main) {
            val toast = appContext.showShortToast(msg)
            lastToastReference = WeakReference(toast)
        }
    }

    /**
     * Encrypts the field's text (or selection) in place to the recipient set
     * in Settings > Encryption, so plaintext is replaced by ciphertext before
     * the host app sees it. The founding feature. Passphrase-in-place is a
     * later slice (it needs secret entry inside the keyboard).
     */
    private fun handleCrakeEncrypt() {
        val recipient = prefs.internal.crakeActiveRecipient.get().trim()
        if (recipient.isEmpty()) {
            crakeToast("Set who you're messaging in Crake > Encryption first")
            DynamicIslandManager.post(
                IslandNotification(
                    id = "crypto_encrypt_no_recipient",
                    title = "Recipient Needed 🔒",
                    subtitle = "Set contact in Crake Settings > Encryption first",
                    emoji = "🔑",
                    accentColor = Color(0xFFF08A8A),
                    priority = IslandPriority.HIGH,
                )
            )
            return
        }
        val source = editorInstance.getCryptoSourceText()
        if (source.isBlank()) {
            crakeToast("Nothing to encrypt")
            DynamicIslandManager.post(
                IslandNotification(
                    id = "crypto_encrypt_empty",
                    title = "Nothing to Encrypt 🔒",
                    subtitle = "Type a message in the text field to seal it",
                    emoji = "🔒",
                    accentColor = Color(0xFFF08A8A),
                    priority = IslandPriority.NORMAL,
                )
            )
            return
        }
        if (org.florisboard.libnative.FlorisNative.cryptoScheme(source).isNotEmpty()) {
            crakeToast("This already looks encrypted")
            DynamicIslandManager.post(
                IslandNotification(
                    id = "crypto_already_encrypted",
                    title = "Already Encrypted 🛡️",
                    subtitle = "This text is already a sealed Crake block",
                    emoji = "🛡️",
                    accentColor = Color(0xFF38BDF8),
                    priority = IslandPriority.NORMAL,
                )
            )
            return
        }
        val r = org.florisboard.libnative.FlorisNative.cryptoEncrypt("publickey", source, recipient)
        if (r.ok) {
            editorInstance.replaceCryptoSourceText(r.value!!)
            crakeToast("Encrypted")
            FlorisImeService.inputFeedbackOrNull()?.crakeCryptoSuccess()
            val recipientLabel = prefs.internal.crakeActiveRecipientLabel.get().trim().ifBlank { "Contact" }
            DynamicIslandManager.post(
                IslandNotification(
                    id = "crypto_in_place_sealed",
                    title = "Message Encrypted 🔒",
                    subtitle = "Sealed to $recipientLabel (X25519 + ChaCha20-Poly1305)",
                    emoji = "🔒",
                    accentColor = Color(0xFF22D3EE),
                    durationMs = 4000L,
                    priority = IslandPriority.HIGH,
                )
            )
        } else {
            crakeToast("Couldn't encrypt: ${r.error}")
            DynamicIslandManager.post(
                IslandNotification(
                    id = "crypto_encrypt_error",
                    title = "Encryption Failed ❌",
                    subtitle = "${r.error}",
                    emoji = "❌",
                    accentColor = Color(0xFFF08A8A),
                    priority = IslandPriority.HIGH,
                )
            )
        }
    }

    /**
     * Decrypts a Crake message in the field (or selection) in place using
     * this device's identity. Public-key messages open with no extra input;
     * passphrase messages are deferred to the Encryption screen for now.
     */
    private fun handleCrakeDecrypt() {
        val source = editorInstance.getCryptoSourceText()
        when (org.florisboard.libnative.FlorisNative.cryptoScheme(source)) {
            "publickey" -> {
                val priv = dev.patrickgold.florisboard.app.settings.crypto.CrakeIdentityStore(appContext.filesDir).privateKeyHex()
                if (priv == null) {
                    crakeToast("No identity yet - open Crake > Encryption")
                    DynamicIslandManager.post(
                        IslandNotification(
                            id = "crypto_decrypt_no_id",
                            title = "No Identity Keypair 🔑",
                            subtitle = "Generate your key in Crake Settings > Encryption",
                            emoji = "🔑",
                            accentColor = Color(0xFFF08A8A),
                            priority = IslandPriority.HIGH,
                        )
                    )
                    return
                }
                val r = org.florisboard.libnative.FlorisNative.cryptoDecrypt("publickey", source, priv)
                if (r.ok) {
                    editorInstance.replaceCryptoSourceText(r.value!!)
                    crakeToast("Decrypted")
                    FlorisImeService.inputFeedbackOrNull()?.crakeCryptoSuccess()
                    DynamicIslandManager.post(
                        IslandNotification(
                            id = "crypto_in_place_unsealed",
                            title = "Message Decrypted 🔓",
                            subtitle = "Plaintext unsealed in-place via X25519 private key",
                            emoji = "🔓",
                            accentColor = Color(0xFF34D399),
                            durationMs = 4000L,
                            priority = IslandPriority.HIGH,
                        )
                    )
                } else {
                    crakeToast("Couldn't decrypt: ${r.error}")
                    DynamicIslandManager.post(
                        IslandNotification(
                            id = "crypto_decrypt_error",
                            title = "Decryption Failed ❌",
                            subtitle = "${r.error}",
                            emoji = "❌",
                            accentColor = Color(0xFFF08A8A),
                            priority = IslandPriority.HIGH,
                        )
                    )
                }
            }
            "passphrase" -> {
                crakeToast("Passphrase message - open Crake > Encryption to unlock")
                DynamicIslandManager.post(
                    IslandNotification(
                        id = "crypto_passphrase_msg",
                        title = "Passphrase Message 🛡️",
                        subtitle = "Open Crake Settings > Encryption to unlock with passphrase",
                        emoji = "🛡️",
                        accentColor = Color(0xFFFBBF24),
                        priority = IslandPriority.NORMAL,
                    )
                )
            }
            else -> {
                crakeToast("No Crake message here")
                DynamicIslandManager.post(
                    IslandNotification(
                        id = "crypto_no_msg",
                        title = "No Sealed Message Found 🔍",
                        subtitle = "Text does not contain a crake-armored block",
                        emoji = "ℹ️",
                        accentColor = Color(0xFF94A3B8),
                        priority = IslandPriority.LOW,
                    )
                )
            }
        }
    }

    /**
     * Handles a [KeyCode.KANA_SWITCHER] event
     */
    private fun handleKanaSwitch() {
        activeState.batchEdit {
            it.isKanaKata = !it.isKanaKata
            it.isCharHalfWidth = false
        }
    }

    /**
     * Handles a [KeyCode.KANA_HIRA] event
     */
    private fun handleKanaHira() {
        activeState.batchEdit {
            it.isKanaKata = false
            it.isCharHalfWidth = false
        }
    }

    /**
     * Handles a [KeyCode.KANA_KATA] event
     */
    private fun handleKanaKata() {
        activeState.batchEdit {
            it.isKanaKata = true
            it.isCharHalfWidth = false
        }
    }

    /**
     * Handles a [KeyCode.KANA_HALF_KATA] event
     */
    private fun handleKanaHalfKata() {
        activeState.batchEdit {
            it.isKanaKata = true
            it.isCharHalfWidth = true
        }
    }

    /**
     * Handles a [KeyCode.CHAR_WIDTH_SWITCHER] event
     */
    private fun handleCharWidthSwitch() {
        activeState.isCharHalfWidth = !activeState.isCharHalfWidth
    }

    /**
     * Handles a [KeyCode.CHAR_WIDTH_SWITCHER] event
     */
    private fun handleCharWidthFull() {
        activeState.isCharHalfWidth = false
    }

    /**
     * Handles a [KeyCode.CHAR_WIDTH_SWITCHER] event
     */
    private fun handleCharWidthHalf() {
        activeState.isCharHalfWidth = true
    }

    override fun onInputKeyDown(data: KeyData) {
        val windowController = FlorisImeService.windowControllerOrNull()
        windowController?.editor?.disableIfNoGestureInProgress()
        when (data.code) {
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.MOVE_START_OF_PAGE,
            KeyCode.MOVE_END_OF_PAGE,
            KeyCode.MOVE_START_OF_LINE,
            KeyCode.MOVE_END_OF_LINE -> {
                editorInstance.massSelection.begin()
            }
            KeyCode.SHIFT -> handleShiftDown(data)
        }
    }

    override fun onInputKeyUp(data: KeyData) = activeState.batchEdit {
        // Key tap telemetry is captured with high-precision touch centroids in TextKeyboardLayout
        val windowController = FlorisImeService.windowControllerOrNull() ?: return@batchEdit
        when (data.code) {
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.MOVE_START_OF_PAGE,
            KeyCode.MOVE_END_OF_PAGE,
            KeyCode.MOVE_START_OF_LINE,
            KeyCode.MOVE_END_OF_LINE -> {
                editorInstance.massSelection.end()
                handleArrow(data.code)
            }
            KeyCode.CAPS_LOCK -> handleCapsLock()
            KeyCode.CHAR_WIDTH_SWITCHER -> handleCharWidthSwitch()
            KeyCode.CHAR_WIDTH_FULL -> handleCharWidthFull()
            KeyCode.CHAR_WIDTH_HALF -> handleCharWidthHalf()
            KeyCode.CLIPBOARD_CUT -> editorInstance.performClipboardCut()
            KeyCode.CLIPBOARD_COPY -> editorInstance.performClipboardCopy()
            KeyCode.CLIPBOARD_PASTE -> editorInstance.performClipboardPaste()
            KeyCode.CLIPBOARD_SELECT -> handleClipboardSelect()
            KeyCode.CLIPBOARD_SELECT_ALL -> editorInstance.performClipboardSelectAll()
            KeyCode.CLIPBOARD_CLEAR_HISTORY -> clipboardManager.clearHistory()
            KeyCode.CLIPBOARD_CLEAR_FULL_HISTORY -> clipboardManager.clearFullHistory()
            KeyCode.CLIPBOARD_CLEAR_PRIMARY_CLIP -> {
                if (prefs.clipboard.clearPrimaryClipAffectsHistoryIfUnpinned.get()) {
                    clipboardManager.primaryClip?.let { clipboardManager.deleteClip(it, onlyIfUnpinned = true) }
                }
                clipboardManager.updatePrimaryClip(null)
                scope.launch(Dispatchers.Main) {
                    appContext.showShortToast(R.string.clipboard__cleared_primary_clip)
                }
            }
            KeyCode.TOGGLE_FLOATING_WINDOW -> windowController.actions.toggleFloatingWindow()
            KeyCode.TOGGLE_COMPACT_LAYOUT -> windowController.actions.toggleCompactLayout()
            KeyCode.COMPACT_LAYOUT_TO_LEFT -> windowController.actions.compactLayoutToLeft()
            KeyCode.COMPACT_LAYOUT_TO_RIGHT -> windowController.actions.compactLayoutToRight()
            KeyCode.TOGGLE_RESIZE_MODE -> windowController.editor.toggleEnabled()
            KeyCode.DELETE -> handleBackwardDelete(OperationUnit.CHARACTERS)
            KeyCode.DELETE_WORD -> handleBackwardDelete(OperationUnit.WORDS)
            KeyCode.ENTER -> handleEnter()
            KeyCode.FORWARD_DELETE -> handleForwardDelete(OperationUnit.CHARACTERS)
            KeyCode.FORWARD_DELETE_WORD -> handleForwardDelete(OperationUnit.WORDS)
            KeyCode.IME_SHOW_UI -> FlorisImeService.showUi()
            KeyCode.IME_HIDE_UI -> FlorisImeService.hideUi()
            KeyCode.IME_PREV_SUBTYPE -> subtypeManager.switchToPrevSubtype()
            KeyCode.IME_NEXT_SUBTYPE -> subtypeManager.switchToNextSubtype()
            KeyCode.IME_UI_MODE_TEXT -> activeState.imeUiMode = ImeUiMode.TEXT
            KeyCode.IME_UI_MODE_MEDIA -> activeState.imeUiMode = ImeUiMode.MEDIA
            KeyCode.IME_UI_MODE_CLIPBOARD -> activeState.imeUiMode = ImeUiMode.CLIPBOARD
            KeyCode.VOICE_INPUT -> FlorisImeService.switchToVoiceInputMethod()
            KeyCode.KANA_SWITCHER -> handleKanaSwitch()
            KeyCode.KANA_HIRA -> handleKanaHira()
            KeyCode.KANA_KATA -> handleKanaKata()
            KeyCode.KANA_HALF_KATA -> handleKanaHalfKata()
            KeyCode.LANGUAGE_SWITCH -> handleLanguageSwitch()
            KeyCode.REDO -> editorInstance.performRedo()
            KeyCode.SETTINGS -> FlorisImeService.launchSettings()
            KeyCode.CRAKE_ENCRYPT -> handleCrakeEncrypt()
            KeyCode.CRAKE_DECRYPT -> handleCrakeDecrypt()
            KeyCode.SHIFT -> handleShiftUp(data)
            KeyCode.SPACE -> handleSpace(data)
            KeyCode.SYSTEM_INPUT_METHOD_PICKER -> InputMethodUtils.showImePicker(appContext)
            KeyCode.SHOW_SUBTYPE_PICKER -> {
                appContext.keyboardManager.value.activeState.isSubtypeSelectionVisible = true
            }
            KeyCode.SYSTEM_PREV_INPUT_METHOD -> FlorisImeService.switchToPrevInputMethod()
            KeyCode.SYSTEM_NEXT_INPUT_METHOD -> FlorisImeService.switchToNextInputMethod()
            KeyCode.TOGGLE_SMARTBAR_VISIBILITY -> scope.launch {
                prefs.smartbar.enabled.let { it.set(!it.get()) }
            }
            KeyCode.TOGGLE_ACTIONS_OVERFLOW -> {
                activeState.isActionsOverflowVisible = !activeState.isActionsOverflowVisible
            }
            KeyCode.TOGGLE_ACTIONS_EDITOR -> {
                activeState.isActionsEditorVisible = !activeState.isActionsEditorVisible
            }
            KeyCode.TOGGLE_INCOGNITO_MODE -> scope.launch { handleToggleIncognitoMode() }
            KeyCode.TOGGLE_AUTOCORRECT -> handleToggleAutocorrect()
            KeyCode.UNDO -> editorInstance.performUndo()
            KeyCode.VIEW_CHARACTERS -> activeState.keyboardMode = KeyboardMode.CHARACTERS
            KeyCode.VIEW_NUMERIC -> activeState.keyboardMode = KeyboardMode.NUMERIC
            KeyCode.VIEW_NUMERIC_ADVANCED -> activeState.keyboardMode = KeyboardMode.NUMERIC_ADVANCED
            KeyCode.VIEW_PHONE -> activeState.keyboardMode = KeyboardMode.PHONE
            KeyCode.VIEW_PHONE2 -> activeState.keyboardMode = KeyboardMode.PHONE2
            KeyCode.VIEW_SYMBOLS -> activeState.keyboardMode = KeyboardMode.SYMBOLS
            KeyCode.VIEW_SYMBOLS2 -> activeState.keyboardMode = KeyboardMode.SYMBOLS2
            KeyCode.URI_COMPONENT_TLD,
            KeyCode.MULTIPLE_CODE_POINTS -> {
                val text = data.asString(isForDisplay = false)
                if (text.isNotEmpty()) {
                    editorInstance.commitText(text)
                }
            }
            else -> {
                if (activeState.imeUiMode == ImeUiMode.MEDIA) {
                    terminatorAutoCommitCandidate()?.let { commitCandidate(it, isAutoCommit = true) }
                    editorInstance.commitText(data.asString(isForDisplay = false))
                    return@batchEdit
                }
                when (activeState.keyboardMode) {
                    KeyboardMode.NUMERIC,
                    KeyboardMode.NUMERIC_ADVANCED,
                    KeyboardMode.PHONE,
                    KeyboardMode.PHONE2 -> when (data.type) {
                        KeyType.CHARACTER,
                        KeyType.NUMERIC -> {
                            val text = data.asString(isForDisplay = false)
                            editorInstance.commitText(text)
                        }
                        else -> when (data.code) {
                            KeyCode.PHONE_PAUSE,
                            KeyCode.PHONE_WAIT -> {
                                val text = data.asString(isForDisplay = false)
                                editorInstance.commitText(text)
                            }
                        }
                    }
                    else -> when (data.type) {
                        KeyType.CHARACTER, KeyType.NUMERIC -> {
                            val text = data.asString(isForDisplay = false)
                            // Hunt 2026-09-18 (finding 18): only a key that
                            // ends a word fires auto-commit: sentence
                            // punctuation, a semicolon, a closing bracket or
                            // quote. Every other non-letter key used to fire
                            // it on the fragment typed so far - ":" after a
                            // scheme, "/", "@", "-", "_", "&", "+" and the
                            // ?123 digits - so "http" + ":" became "HTTP:".
                            // Those characters are part of what is being
                            // typed and now commit raw. (A bare host still
                            // ends at its first "." like a sentence does:
                            // "youtu" + "." is judged before the "." lands.)
                            val isWordTerminator = text.length == 1 &&
                                text[0] in WordTerminatorChars
                            if (isWordTerminator) {
                                terminatorAutoCommitCandidate()?.let { commitCandidate(it, isAutoCommit = true) }
                            }
                            editorInstance.commitChar(text)
                        }
                        else -> {
                            flogError(LogTopic.KEY_EVENTS) { "Received unknown key: $data" }
                        }
                    }
                }
                if (activeState.inputShiftState != InputShiftState.CAPS_LOCK && !inputEventDispatcher.isPressed(KeyCode.SHIFT)) {
                    activeState.inputShiftState = InputShiftState.UNSHIFTED
                }
            }
        }
    }

    override fun onInputKeyCancel(data: KeyData) {
        when (data.code) {
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.MOVE_START_OF_PAGE,
            KeyCode.MOVE_END_OF_PAGE,
            KeyCode.MOVE_START_OF_LINE,
            KeyCode.MOVE_END_OF_LINE -> {
                editorInstance.massSelection.end()
            }
            KeyCode.SHIFT -> handleShiftCancel()
        }
    }

    override fun onInputKeyRepeat(data: KeyData) {
        FlorisImeService.inputFeedbackController()?.keyRepeatedAction(data)
        when (data.code) {
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.MOVE_START_OF_PAGE,
            KeyCode.MOVE_END_OF_PAGE,
            KeyCode.MOVE_START_OF_LINE,
            KeyCode.MOVE_END_OF_LINE -> handleArrow(data.code)
            else -> onInputKeyUp(data)
        }
    }

    private fun reevaluateDebugFlags() {
        val devtoolsEnabled = prefs.devtools.enabled.get()
        activeState.batchEdit {
            activeState.debugShowDragAndDropHelpers = devtoolsEnabled && prefs.devtools.showDragAndDropHelpers.get()
        }
    }

    fun onHardwareKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> {
                handleHardwareKeyboardSpace()
                return true
            }
            KeyEvent.KEYCODE_ENTER -> {
                handleEnter()
                return true
            }
            KeyEvent.KEYCODE_DEL -> {
                return event?.hasNoModifiers() == true && editorInstance.takeBackAutocorrect()
            }
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> {
                inputEventDispatcher.sendDown(TextKeyData.SHIFT)
                return true
            }
            else -> return false
        }
    }

    fun onHardwareKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> {
                inputEventDispatcher.sendUp(TextKeyData.SHIFT)
                return true
            }
            else -> return false
        }
    }

    inner class KeyboardManagerResources {
        val composers = MutableStateFlow<Map<ExtensionComponentName, Composer>>(emptyMap())
        val currencySets = MutableStateFlow<Map<ExtensionComponentName, CurrencySet>>(emptyMap())
        val layouts = MutableStateFlow<Map<LayoutType, Map<ExtensionComponentName, LayoutArrangementComponent>>>(emptyMap())
        val popupMappings = MutableStateFlow<Map<ExtensionComponentName, PopupMappingComponent>>(emptyMap())
        val punctuationRules = MutableStateFlow<Map<ExtensionComponentName, PunctuationRule>>(emptyMap())
        val subtypePresets = MutableStateFlow<List<SubtypePreset>>(emptyList())

        val anyChangedVersion = MutableStateFlow(0)

        init {
            extensionManager.keyboardExtensions.collectIn(scope) { keyboardExtensions ->
                parseKeyboardExtensions(keyboardExtensions)
            }
        }

        private fun parseKeyboardExtensions(keyboardExtensions: List<KeyboardExtension>) {
            val localComposers = mutableMapOf<ExtensionComponentName, Composer>()
            val localCurrencySets = mutableMapOf<ExtensionComponentName, CurrencySet>()
            val localLayouts = mutableMapOf<LayoutType, MutableMap<ExtensionComponentName, LayoutArrangementComponent>>()
            val localPopupMappings = mutableMapOf<ExtensionComponentName, PopupMappingComponent>()
            val localPunctuationRules = mutableMapOf<ExtensionComponentName, PunctuationRule>()
            val localSubtypePresets = mutableListOf<SubtypePreset>()
            for (layoutType in LayoutType.entries) {
                localLayouts[layoutType] = mutableMapOf()
            }
            for (keyboardExtension in keyboardExtensions) {
                keyboardExtension.composers.forEach { composer ->
                    localComposers[ExtensionComponentName(keyboardExtension.meta.id, composer.id)] = composer
                }
                keyboardExtension.currencySets.forEach { currencySet ->
                    localCurrencySets[ExtensionComponentName(keyboardExtension.meta.id, currencySet.id)] = currencySet
                }
                keyboardExtension.layouts.forEach { (type, layoutComponents) ->
                    for (layoutComponent in layoutComponents) {
                        localLayouts[LayoutType.entries.first { it.id == type }]!![ExtensionComponentName(keyboardExtension.meta.id, layoutComponent.id)] = layoutComponent
                    }
                }
                keyboardExtension.popupMappings.forEach { popupMapping ->
                    localPopupMappings[ExtensionComponentName(keyboardExtension.meta.id, popupMapping.id)] = popupMapping
                }
                keyboardExtension.punctuationRules.forEach { punctuationRule ->
                    localPunctuationRules[ExtensionComponentName(keyboardExtension.meta.id, punctuationRule.id)] = punctuationRule
                }
                localSubtypePresets.addAll(keyboardExtension.subtypePresets)
            }
            localSubtypePresets.sortBy { it.locale.displayName() }
            for (languageCode in listOf("en-CA", "en-AU", "en-UK", "en-US")) {
                val index: Int = localSubtypePresets.indexOfFirst { it.locale.languageTag() == languageCode }
                if (index > 0) {
                    localSubtypePresets.add(0, localSubtypePresets.removeAt(index))
                }
            }
            subtypePresets.value = localSubtypePresets
            composers.value = localComposers
            currencySets.value = localCurrencySets
            layouts.value = localLayouts
            popupMappings.value = localPopupMappings
            punctuationRules.value = localPunctuationRules
            anyChangedVersion.update { it + 1 }
        }
    }

    private inner class ComputingEvaluatorImpl(
        override val version: Int,
        override val keyboard: Keyboard,
        override val editorInfo: FlorisEditorInfo,
        override val state: KeyboardState,
        override val subtype: Subtype,
    ) : ComputingEvaluator {

        override fun context(): Context = appContext

        val androidKeyguardManager = context().systemService(AndroidKeyguardManager::class)

        override fun displayLanguageNamesIn(): DisplayLanguageNamesIn {
            return prefs.localization.displayLanguageNamesIn.get()
        }

        override fun evaluateEnabled(data: KeyData): Boolean {
            return when (data.code) {
                KeyCode.CLIPBOARD_COPY,
                KeyCode.CLIPBOARD_CUT -> {
                    state.isSelectionMode && editorInfo.isRichInputEditor
                }
                KeyCode.CLIPBOARD_PASTE -> {
                    !androidKeyguardManager.let { it.isDeviceLocked || it.isKeyguardLocked }
                        && clipboardManager.canBePasted(clipboardManager.primaryClip)
                }
                KeyCode.CLIPBOARD_CLEAR_PRIMARY_CLIP -> {
                    clipboardManager.canBePasted(clipboardManager.primaryClip)
                }
                KeyCode.CLIPBOARD_SELECT_ALL -> {
                    editorInfo.isRichInputEditor
                }
                KeyCode.TOGGLE_INCOGNITO_MODE -> when (prefs.suggestion.incognitoMode.get()) {
                    IncognitoMode.FORCE_OFF, IncognitoMode.FORCE_ON -> false
                    IncognitoMode.DYNAMIC_ON_OFF -> !editorInfo.imeOptions.flagNoPersonalizedLearning
                }
                KeyCode.LANGUAGE_SWITCH -> {
                    subtypeManager.subtypes.size > 1
                }
                else -> true
            }
        }

        override fun evaluateVisible(data: KeyData): Boolean {
            return when (data.code) {
                KeyCode.IME_UI_MODE_TEXT,
                KeyCode.IME_UI_MODE_MEDIA -> {
                    val tempUtilityKeyAction = when {
                        prefs.keyboard.utilityKeyEnabled.get() -> prefs.keyboard.utilityKeyAction.get()
                        else -> UtilityKeyAction.DISABLED
                    }
                    when (tempUtilityKeyAction) {
                        UtilityKeyAction.DISABLED,
                        UtilityKeyAction.SWITCH_LANGUAGE,
                        UtilityKeyAction.SWITCH_KEYBOARD_APP -> false
                        UtilityKeyAction.SWITCH_TO_EMOJIS -> true
                        UtilityKeyAction.DYNAMIC_SWITCH_LANGUAGE_EMOJIS -> !shouldShowLanguageSwitch()
                    }
                }
                KeyCode.LANGUAGE_SWITCH -> {
                    val tempUtilityKeyAction = when {
                        prefs.keyboard.utilityKeyEnabled.get() -> prefs.keyboard.utilityKeyAction.get()
                        else -> UtilityKeyAction.DISABLED
                    }
                    when (tempUtilityKeyAction) {
                        UtilityKeyAction.DISABLED,
                        UtilityKeyAction.SWITCH_TO_EMOJIS -> false
                        UtilityKeyAction.SWITCH_LANGUAGE,
                        UtilityKeyAction.SWITCH_KEYBOARD_APP -> true
                        UtilityKeyAction.DYNAMIC_SWITCH_LANGUAGE_EMOJIS -> shouldShowLanguageSwitch()
                    }
                }
                else -> true
            }
        }

        override fun isSlot(data: KeyData): Boolean {
            return CurrencySet.isCurrencySlot(data.code)
        }

        override fun slotData(data: KeyData): KeyData? {
            return subtypeManager.getCurrencySet(subtype).getSlot(data.code)
        }

        fun asSmartbarQuickActionsEvaluator(): ComputingEvaluatorImpl {
            return ComputingEvaluatorImpl(
                version = version,
                keyboard = SmartbarQuickActionsKeyboard,
                editorInfo = editorInfo,
                state = state,
                subtype = Subtype.DEFAULT,
            )
        }
    }
}
