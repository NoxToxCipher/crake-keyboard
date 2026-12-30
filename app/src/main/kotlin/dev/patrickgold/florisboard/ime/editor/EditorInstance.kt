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

package dev.patrickgold.florisboard.ime.editor

import android.content.ClipDescription
import android.content.ContentUris
import android.content.Context
import android.view.KeyEvent
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import dev.patrickgold.florisboard.FlorisImeService
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.appContext
import dev.patrickgold.florisboard.clipboardManager
import dev.patrickgold.florisboard.ime.ImeUiMode
import dev.patrickgold.florisboard.ime.clipboard.provider.ClipboardFileStorage
import dev.patrickgold.florisboard.ime.clipboard.provider.ClipboardItem
import dev.patrickgold.florisboard.ime.clipboard.provider.ItemType
import dev.patrickgold.florisboard.ime.input.InputShiftState
import dev.patrickgold.florisboard.ime.keyboard.IncognitoMode
import dev.patrickgold.florisboard.ime.keyboard.KeyboardMode
import dev.patrickgold.florisboard.ime.nlp.MergedWordSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.TokenRewindTracker
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.text.composing.Appender
import dev.patrickgold.florisboard.ime.text.composing.Composer
import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import dev.patrickgold.florisboard.keyboardManager
import dev.patrickgold.florisboard.lib.ext.ExtensionComponentName
import dev.patrickgold.florisboard.nlpManager
import org.florisboard.libnative.FlorisNative
import dev.patrickgold.florisboard.subtypeManager
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.florisboard.lib.android.showShortToast

/**
 * Whether [char] continues the punctuation already written, so the
 * space the keyboard put after it must come back out: "Hello!" + "?"
 * is "Hello!?" and ".." grows into "...".
 *
 * Only `!`, `?` and `.` chain. A colon or semicolon after a sentence is
 * the start of something new -- almost always a smiley -- and gluing it
 * on made ":)" impossible to type at the end of a sentence: "Hello. "
 * + ":" came out as "Hello.:" and the ")" then closed up behind it
 * (field report 2026-09-19). English has no ".:" or ".;" to protect.
 */
internal fun punctuationChainsOnto(previous: Char, char: String): Boolean {
    if (char.length != 1) return false
    val chains = { c: Char -> c == '!' || c == '?' || c == '.' }
    return chains(char[0]) && chains(previous)
}

class EditorInstance(context: Context) : AbstractEditorInstance(context) {
    companion object {
        private const val SPACE = " "
    }

    private val prefs by FlorisPreferenceStore
    private val appContext by context.appContext()
    private val clipboardManager by context.clipboardManager()
    private val keyboardManager by context.keyboardManager()
    private val subtypeManager by context.subtypeManager()
    private val nlpManager by context.nlpManager()

    private val activeState get() = keyboardManager.activeState
    val autoSpace = AutoSpaceState()
    val phantomSpace = PhantomSpaceState()
    val massSelection = MassSelectionState()
    val tokenRewindTracker = TokenRewindTracker(learn = { typed, meant -> nlpManager.learnCorrection(typed, meant) })
    private val autocorrectUndo = AutocorrectUndo()

    private fun currentInputConnection() = FlorisImeService.currentInputConnection()

    /**
     * Makes several changes reach the app as one. Taking the typed letters out
     * and putting the word in used to be reported as two cursor moves, and the
     * second one cancelled the space owed to the next word.
     */
    private inline fun <T> asOneEdit(edit: () -> T): T {
        val ic = currentInputConnection()
        ic?.beginBatchEdit()
        try {
            return edit()
        } finally {
            ic?.endBatchEdit()
        }
    }

    override fun handleStartInputView(editorInfo: FlorisEditorInfo, isRestart: Boolean) {
        tokenRewindTracker.reset()
        // Some apps restart input after every change they make to the text. The
        // offer checks position and text itself, so it survives that.
        if (!isRestart) autocorrectUndo.reset()
        autoSpace.setInactive()
        if (!prefs.correction.rememberCapsLockState.get()) {
            activeState.inputShiftState = InputShiftState.UNSHIFTED
        }
        activeState.isActionsOverflowVisible = false
        activeState.isActionsEditorVisible = false
        super.handleStartInputView(editorInfo, isRestart)
        val keyboardMode = when (editorInfo.inputAttributes.type) {
            InputAttributes.Type.NUMBER -> {
                activeState.keyVariation = KeyVariation.NORMAL
                KeyboardMode.NUMERIC
            }
            InputAttributes.Type.PHONE -> {
                activeState.keyVariation = KeyVariation.NORMAL
                KeyboardMode.PHONE
            }
            InputAttributes.Type.TEXT -> {
                activeState.keyVariation = when (editorInfo.inputAttributes.variation) {
                    InputAttributes.Variation.EMAIL_ADDRESS,
                    InputAttributes.Variation.WEB_EMAIL_ADDRESS,
                    -> {
                        KeyVariation.EMAIL_ADDRESS
                    }
                    InputAttributes.Variation.PASSWORD,
                    InputAttributes.Variation.VISIBLE_PASSWORD,
                    InputAttributes.Variation.WEB_PASSWORD,
                    -> {
                        KeyVariation.PASSWORD
                    }
                    InputAttributes.Variation.URI -> {
                        KeyVariation.URI
                    }
                    else -> {
                        KeyVariation.NORMAL
                    }
                }
                KeyboardMode.CHARACTERS
            }
            else -> {
                activeState.keyVariation = KeyVariation.NORMAL
                KeyboardMode.CHARACTERS
            }
        }
        activeState.keyboardMode = keyboardMode
        applySuggestionPrefs(editorInfo)
    }

    init {
        // A field can open before the saved settings are in. It used to keep
        // the defaults until the next field, incognito off among them.
        if (!appContext.preferenceStoreLoaded.value) scope.launch {
            appContext.preferenceStoreLoaded.first { it }
            if (activeInfo != FlorisEditorInfo.Unspecified) applySuggestionPrefs(activeInfo)
        }
    }

    private fun applySuggestionPrefs(editorInfo: FlorisEditorInfo) {
        activeState.isComposingEnabled = when (editorInfo.inputAttributes.type) {
            InputAttributes.Type.NUMBER, InputAttributes.Type.PHONE -> false
            else -> activeState.keyVariation != KeyVariation.PASSWORD &&
                prefs.suggestion.enabled.get()// &&
            //!instance.inputAttributes.flagTextAutoComplete &&
            //!instance.inputAttributes.flagTextNoSuggestions
        }
        activeState.isIncognitoMode = when (prefs.suggestion.incognitoMode.get()) {
            IncognitoMode.FORCE_OFF -> false
            IncognitoMode.FORCE_ON -> true
            IncognitoMode.DYNAMIC_ON_OFF -> {
                editorInfo.imeOptions.flagNoPersonalizedLearning || prefs.suggestion.forceIncognitoModeFromDynamic.get()
            }
        }
    }

    override fun handleSelectionUpdate(oldSelection: EditorRange, newSelection: EditorRange, composing: EditorRange) {
        phantomSpace.setInactiveFromUpdate()
        if (massSelection.isActive) {
            super.handleMassSelectionUpdate(newSelection, composing)
        } else {
            super.handleSelectionUpdate(oldSelection, newSelection, composing)
        }
    }

    override fun determineComposingEnabled(): Boolean {
        return activeState.isComposingEnabled && nlpManager.isSuggestionOn()
    }

    override fun determineComposer(composerName: ExtensionComponentName): Composer {
        return keyboardManager.resources.composers.value[composerName] ?: Appender
    }

    override fun shouldDetermineComposingRegion(editorInfo: FlorisEditorInfo): Boolean {
        return super.shouldDetermineComposingRegion(editorInfo) &&
            (phantomSpace.isInactive || phantomSpace.showComposingRegion)
    }

    /**
     * Sets the selection of the input editor to the specified [start] and [end] values. This method does nothing if
     * the input connection is not valid or if the input editor is raw.
     *
     * @param start The start of the selection (inclusive). May be any value ranging from -1 to positive infinity.
     * @param end The end of the selection (exclusive). May be any value ranging from -1 to positive infinity.
     *
     * @return True on success or if the selection is already at specified position, false otherwise.
     */
    fun setSelection(start: Int, end: Int): Boolean {
        autocorrectUndo.disarm()
        autoSpace.setInactive()
        phantomSpace.setInactive()
        val selection = EditorRange.normalized(start, end)
        return super.setSelection(selection)
    }

    private fun shouldInsertAutoSpaceBefore(text: String): Boolean {
        if (!prefs.correction.autoSpacePunctuation.get() || text.isEmpty()) return false
        if (activeInfo.isRawInputEditor) return false
        if (activeState.keyVariation != KeyVariation.NORMAL) return false

        val isApostrophe = text.length == 1 && (text[0] == '\'' || text[0] == '’' || text[0] == '‘' || text[0] == '´' || text[0] == '`')
        if (isApostrophe) return false

        val currentWord = activeContent.currentWordText
        if (currentWord.contains('@') || currentWord.contains("http") || currentWord.contains("www") || currentWord.startsWith(".") || currentWord.startsWith("/")) {
            return false
        }

        val punctuationRule = nlpManager.getActivePunctuationRule()
        val textBefore = activeContent.getTextBeforeCursor(1)
        return textBefore.isNotEmpty() && !textBefore.last().isWhitespace() &&
            punctuationRule.symbolsFollowingAutoSpace.contains(text.first())
    }

    private fun shouldInsertAutoSpaceAfter(text: String): Boolean {
        if (!prefs.correction.autoSpacePunctuation.get() || text.isEmpty()) return false
        if (activeInfo.isRawInputEditor) return false
        if (activeState.keyVariation != KeyVariation.NORMAL) return false
        // There is already a space to the right of the cursor, so putting
        // one in would make two. This is what happens when a sentence is
        // added INSIDE a paragraph that was already written: the full stop
        // brings its own space and lands on top of the one that was there
        // (field report 2026-09-19). The space key still types a space, so
        // a deliberate double space is always one press away.
        if (activeContent.textAfterSelection.startsWith(' ')) return false

        val isApostrophe = text.length == 1 && (text[0] == '\'' || text[0] == '’' || text[0] == '‘' || text[0] == '´' || text[0] == '`')
        if (isApostrophe) return false

        val content = activeContent
        val before = content.textBeforeSelection
        return wantsSpaceAfter(
            mark = text.first(),
            before = if (autoSpace.isActive(content)) before.dropLast(1) else before,
            marks = nlpManager.getActivePunctuationRule().symbolsPrecedingAutoSpace,
        )
    }

    /** Types a space on the keyboard's own account, such as the one after a tapped suggestion. */
    fun commitAutoSpace(): Boolean = commitText(SPACE).also { markAutoSpace() }

    /**
     * Whether the space bar should do nothing, because the space it would type
     * is already there. Says yes once; the next press types a second space.
     */
    fun consumeAutoSpace(): Boolean = autoSpace.isActive(activeContent).also { autoSpace.setInactive() }

    private fun markAutoSpace() = autoSpace.setActive(activeContent.selection.end)

    override fun commitChar(char: String): Boolean {
        val cursor = activeContent.selection.start
        return commitCharSpaced(char).also {
            val content = activeContent
            val inserted = content.textBeforeSelection.takeLast((content.selection.start - cursor).coerceAtLeast(0))
            autocorrectUndo.onTextCommitted(char, cursor, inserted)
        }
    }

    private fun commitCharSpaced(char: String): Boolean {
        val isApostrophe = char.length == 1 && (char[0] == '\'' || char[0] == '’' || char[0] == '‘' || char[0] == '´' || char[0] == '`')
        if (isApostrophe) {
            // Contraction & quote apostrophes must never trigger auto-spacing or phantom spaces
            autoSpace.setInactive()
            phantomSpace.setInactive()
            return super.commitChar(
                char = char,
                deletePreviousSpace = false,
                insertSpaceBeforeChar = false,
                insertSpaceAfterChar = false,
            )
        }
        val textBefore = activeContent.textBeforeSelection
        val hasTrailingSpace = textBefore.endsWith(' ')
        val textBeforeTrimmed = if (hasTrailingSpace) textBefore.trimEnd() else textBefore
        val isRepeatingPunctuation = textBeforeTrimmed.isNotEmpty() &&
            punctuationChainsOnto(textBeforeTrimmed.last(), char)

        if (isRepeatingPunctuation) {
            val isDeletePreviousSpace = hasTrailingSpace
            val shouldAutoSpaceAfter = prefs.correction.autoSpacePunctuation.get() &&
                activeState.keyVariation == KeyVariation.NORMAL &&
                !activeInfo.isRawInputEditor &&
                // ... and not when there is already a space to the right
                !activeContent.textAfterSelection.startsWith(' ')
            autoSpace.setInactive()
            phantomSpace.setInactive()
            return super.commitChar(
                char = char,
                deletePreviousSpace = isDeletePreviousSpace,
                insertSpaceBeforeChar = false,
                insertSpaceAfterChar = shouldAutoSpaceAfter,
            ).also { if (shouldAutoSpaceAfter) markAutoSpace() }
        }

        val isInsertAutoSpaceBeforeChar = shouldInsertAutoSpaceBefore(char)
        val isInsertAutoSpaceAfterChar = shouldInsertAutoSpaceAfter(char)
        // "tomorrow " + "." closes up, whoever's idea the space after it is.
        val closesUp = char.singleOrNull()?.let { it in ".,?!)]}" || it == '"' && !quoteOpens(textBefore) } == true
        val isDeletePreviousSpace = (isInsertAutoSpaceAfterChar || closesUp) && autoSpace.isActive(activeContent)
        autoSpace.setInactive()
        val isPhantomSpaceActive = phantomSpace.determine(char)
        phantomSpace.setInactive()

        if (char == " " || char == "\n" || char == "." || char == "!" || char == "?" || char == ",") {
            reportTypedToken()
        }

        return super.commitChar(
            char = char,
            deletePreviousSpace = isDeletePreviousSpace,
            insertSpaceBeforeChar = isInsertAutoSpaceBeforeChar || isPhantomSpaceActive,
            insertSpaceAfterChar = isInsertAutoSpaceAfterChar,
        ).also { if (isInsertAutoSpaceAfterChar) markAutoSpace() }
    }

    /**
     * Commits the given [text] to this editor instance and adjusts both the cursor position and
     * composing region, if any.
     *
     * This method overwrites any selected text and replaces it with given [text]. If there is no
     * text selected (selection is in cursor mode), then this method will insert the [text] after
     * the cursor, then set the cursor position to the first character after the inserted text.
     *
     * @param text The text to commit.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    override fun commitText(text: String): Boolean {
        // The space bar comes through here and not through commitChar.
        if (text == " ") reportTypedToken()
        autocorrectUndo.onTextCommitted(text, activeContent.selection.start)
        val isPhantomSpaceActive = phantomSpace.determine(text)
        autoSpace.setInactive()
        phantomSpace.setInactive()
        return if (isPhantomSpaceActive) {
            super.commitText("$SPACE$text")
        } else {
            super.commitText(text)
        }
    }

    /** Tells the tracker about the word that ends at the cursor. */
    private fun reportTypedToken() {
        val content = activeContent
        if (content.selection.isNotValid) return
        val before = content.textBeforeSelection
        val body = before.trimEnd()
        val token = body.takeLastWhile { !it.isWhitespace() }
        if (token.isEmpty()) return
        tokenRewindTracker.onTokenCommitted(
            token = token,
            start = content.selection.start - (before.length - body.length) - token.length,
            isRawTyping = true,
            keyVariation = activeState.keyVariation,
            packageName = activeInfo.packageName,
            // Incognito learns nothing, corrections included.
            learnAsCorrection = !activeState.isIncognitoMode,
        )
    }

    /**
     * At the end of a word: the word the person took back from autocorrect, if
     * they are keeping it. See [AutocorrectUndo.wordEnds].
     */
    fun wordTakenBack(isDecisive: Boolean): AutocorrectUndo.Kept? {
        val content = activeContent
        return autocorrectUndo.wordEnds(content.selection.start, content.textBeforeSelection, isDecisive)
    }

    /**
     * Completes the given [candidate] in the current composing region. Does nothing if the current
     * input editor is not rich or if the input connection is invalid.
     *
     * Current phantom space state is respected and a space char will be inserted accordingly.
     * Phantom space will be activated if the text is committed.
     *
     * @param candidate The candidate to complete in this editor.
     * @param isAutoCommit True when the engine chose this candidate on
     *   space/punctuation rather than the user tapping it; such a commit
     *   must not be learned as the user's own correction.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun commitCompletion(candidate: SuggestionCandidate, isAutoCommit: Boolean = false): Boolean {
        val text = candidate.text.toString()
        if (text.isEmpty() || activeInfo.isRawInputEditor) return false
        val content = activeContent

        // Delete whatever token or shortcut trigger was typed before cursor (e.g. "!addr", "!time", "omw")
        // A merged-word candidate repairs a spurious mid-word space, so its
        // deletion span is BOTH fragments plus the whitespace between them
        // ("shou kd" -> "should" replaces all seven characters).
        // A word candidate that carries the span it was computed for
        // replaces exactly that span. Hunt 2026-09-18 (finding 17): the
        // engine judges only the trailing letter run ("youtu"), but this
        // deleted the whole run ("https://youtu"), so a youtu.be link became
        // "youth", "john@gmial" lost its "john@", and "\"teh" its quote.
        // A span that no longer ends the run means the text moved under the
        // candidate; the whole-run fallback is then the old behaviour.
        val wholeRun = content.textBeforeSelection.takeLastWhile { !it.isWhitespace() }
        val judgedSpan = (candidate as? WordSuggestionCandidate)?.replacesText
        // An empty span: a stroke that was read but not typed. The word in front
        // of the cursor is an earlier one, and it used to be deleted.
        val addsOnly = judgedSpan != null && judgedSpan.isEmpty()
        val tokenBeforeCursor = when {
            addsOnly -> ""
            candidate is MergedWordSuggestionCandidate ->
                content.textBeforeSelection.takeLast(mergedTokenSpan(content.textBeforeSelection, candidate.fragments))
            !judgedSpan.isNullOrEmpty() && wholeRun.endsWith(judgedSpan) -> judgedSpan
            else -> wholeRun
        }
        val start = content.selection.start - tokenBeforeCursor.length
        return asOneEdit {
            if (tokenBeforeCursor.isNotEmpty()) {
                runBlocking {
                    deleteAroundCursor(OperationUnit.CHARACTERS, OperationScope.BEFORE_CURSOR, n = tokenBeforeCursor.length)
                }
            } else if (!addsOnly && content.composing.isValid) {
                super.finalizeComposingText("")
            }

            val isPhantomSpaceActive = phantomSpace.determine(text, forceActive = addsOnly)
            val committed = if (isPhantomSpaceActive) "$SPACE$text" else text
            phantomSpace.setActive(showComposingRegion = false)
            tokenRewindTracker.onTokenCommitted(
                token = text,
                start = if (isPhantomSpaceActive) start + 1 else start,
                isRawTyping = false,
                keyVariation = activeState.keyVariation,
                packageName = activeInfo.packageName,
                learnAsCorrection = !isAutoCommit && !activeState.isIncognitoMode,
                // What the user actually typed: if they erase the engine's word
                // and type another, THAT pair is the correction worth learning.
                typedOriginal = if (isAutoCommit && !activeState.isIncognitoMode) tokenBeforeCursor else null,
            )
            super.commitText(committed).also {
                updateLastCommitPosition()
                // Only the engine's own guesses (they carry the span they judged).
                // A snippet was asked for by typing its shortcut.
                if (isAutoCommit && !judgedSpan.isNullOrEmpty()) {
                    autocorrectUndo.arm(
                        original = if (isPhantomSpaceActive) "$SPACE$tokenBeforeCursor" else tokenBeforeCursor,
                        committed = committed,
                        cursor = activeContent.selection.start,
                        candidate = candidate,
                    )
                } else {
                    autocorrectUndo.disarm()
                }
            }
        }
    }

    /**
     * One backspace immediately after an auto-correction puts back what the
     * person typed, without the space, ready to be left alone or changed
     * ("galah" -> "gala " -> backspace -> "galah"). Returns true when it did;
     * the caller must then skip its normal delete.
     */
    fun takeBackAutocorrect(): Boolean {
        if (activeInfo.isRawInputEditor) return false
        val content = activeContent
        if (content.selection.isSelectionMode) return false
        val tail = content.textBeforeSelection
        val change = autocorrectUndo.takeBack(content.selection.start, tail) ?: return false
        autoSpace.setInactive()
        phantomSpace.setInactive()
        tokenRewindTracker.onTextDeleted(change.start, change.cursor, textBefore = tail)
        runBlocking {
            deleteAroundCursor(
                OperationUnit.CHARACTERS,
                OperationScope.BEFORE_CURSOR,
                n = change.committed.length,
            )
        }
        dev.patrickgold.florisboard.ime.nlp.FlightRecorderManager.logManualRevertOrRetype(
            deletedWord = change.committed.trim(),
            retypedWord = change.original.trim(),
            contextBefore = tail,
            keyVariation = activeState.keyVariation,
            packageName = activeInfo.packageName,
        )
        return super.commitText(change.original)
    }

    /**
     * Commit a word generated by a gesture.
     *
     * Ignores the current phantom space state and will insert a space depending on the character
     * before selection start. Phantom space will be activated if the text is committed.
     *
     * @param text The text to commit in this editor.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    /**
     * Rewrites the word BEFORE the one just committed, when the word just
     * committed is what settles it. "its" and "it's" are indistinguishable
     * as they are typed -- the shipped language model holds no apostrophe
     * tokens and both sit at corpus 253 -- so the engine is asked again once
     * the next word is in (field report 2026-09-19).
     *
     * Deliberately narrow: the text before the cursor must end with exactly
     * "<word> <word> " and nothing may be selected, so a cursor that moved,
     * a multi-space gap or a punctuation mark between the two words all
     * mean no rewrite. Runs inside one batch edit so the field sees a
     * single change.
     */
    fun applyRetroWordFix() {
        if (activeInfo.isRawInputEditor) return
        if (!FlorisNative.isAvailable()) return
        val content = activeContent
        if (content.selection.isSelectionMode) return
        val before = content.textBeforeSelection
        if (!before.endsWith(' ')) return
        val body = before.dropLast(1)
        val next = body.takeLastWhile { it.isLetter() || it == '\'' || it == '’' }
        if (next.isEmpty() || next.length == body.length) return
        val beforeNext = body.dropLast(next.length)
        if (!beforeNext.endsWith(' ')) return
        val prev = beforeNext.dropLast(1).takeLastWhile { it.isLetter() || it == '\'' || it == '’' }
        if (prev.isEmpty()) return
        val fixed = FlorisNative.retroWordFix(prev, next) ?: return
        if (fixed == prev) return
        val span = prev.length + 1 + next.length + 1
        val isOwnSpace = autoSpace.isActive(content)
        asOneEdit {
            runBlocking {
                deleteAroundCursor(OperationUnit.CHARACTERS, OperationScope.BEFORE_CURSOR, n = span)
            }
            super.commitText("$fixed $next ")
        }
        if (isOwnSpace) markAutoSpace()
        autocorrectUndo.onTextBeforeShifted(fixed.length - prev.length)
        updateLastCommitPosition()
    }

    fun commitFlickPrediction(text: String): Boolean {
        if (text.isEmpty() || activeInfo.isRawInputEditor) return false
        autocorrectUndo.disarm()
        val content = activeContent
        val wordPrefix = if (content.composing.isValid) {
            content.composingText
        } else {
            content.textBeforeSelection.takeLastWhile { it.isLetter() || it == '\'' }
        }
        return asOneEdit {
            if (wordPrefix.isNotEmpty()) {
                runBlocking {
                    deleteAroundCursor(OperationUnit.CHARACTERS, OperationScope.BEFORE_CURSOR, n = wordPrefix.length)
                }
            }
            phantomSpace.setActive(showComposingRegion = false)
            tokenRewindTracker.onTokenCommitted(
                token = text,
                start = content.selection.start - wordPrefix.length,
                isRawTyping = false,
                keyVariation = activeState.keyVariation,
                packageName = activeInfo.packageName,
                learnAsCorrection = !activeState.isIncognitoMode,
                // What the person had actually typed, so a flick they did not
                // mean is remembered as the engine's guess and not as their
                // word (2026-09-19).
                typedOriginal = wordPrefix.takeIf { it.isNotEmpty() }?.toString(),
            )
            val around = activeContent
            val space = if (needsSpaceBefore(around.textAfterSelection, around.textBeforeSelection + text)) SPACE else ""
            super.commitText("$text$space").also {
                updateLastCommitPosition()
                // The keyboard's own space, so a full stop or a second space takes its place.
                if (space.isNotEmpty()) markAutoSpace() else autoSpace.setInactive()
            }
        }
    }

    fun commitGesture(text: String): Boolean {
        if (text.isEmpty() || activeInfo.isRawInputEditor) return false
        autocorrectUndo.disarm()
        val isPhantomSpaceActive = phantomSpace.determine(text, forceActive = true)
        phantomSpace.setActive(showComposingRegion = true)
        tokenRewindTracker.onTokenCommitted(
            token = text,
            start = activeContent.selection.start + if (isPhantomSpaceActive) 1 else 0,
            isRawTyping = false,
            keyVariation = activeState.keyVariation,
            packageName = activeInfo.packageName,
            learnAsCorrection = !activeState.isIncognitoMode,
        )
        return if (isPhantomSpaceActive) {
            super.commitText("$SPACE$text")
        } else {
            super.commitText(text)
        }.also {
            updateLastCommitPosition()
        }
    }

    /**
     * Commits the given [ClipboardItem]. If the clip data is text (incl. HTML), it delegates to [commitText].
     * If the item has a content URI (and the EditText supports it), the item is committed as rich data.
     * This allows for committing (e.g) images.
     *
     * @param item The ClipboardItem to commit
     *
     * @return True on success, false if something went wrong.
     */
    fun commitClipboardItem(item: ClipboardItem?): Boolean {
        if (item == null) return false
        val mimeTypes = item.mimeTypes
        return when (item.type) {
            ItemType.TEXT -> {
                commitText(item.text.toString()).also {
                    updateLastCommitPosition()
                }
            }
            ItemType.IMAGE, ItemType.VIDEO -> {
                item.uri ?: return false
                val id = ContentUris.parseId(item.uri)
                val file = ClipboardFileStorage.getFileForId(appContext, id)
                if (!file.exists()) return false
                val inputContentInfo = InputContentInfoCompat(
                    item.uri,
                    ClipDescription("clipboard media file", mimeTypes.toTypedArray()),
                    null,
                )
                val ic = currentInputConnection() ?: return false
                ic.finishComposingText()
                val flags = InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION
                InputConnectionCompat.commitContent(ic, activeInfo.base, inputContentInfo, flags, null)
            }
        }.also {
            if (prefs.clipboard.historyHideOnPaste.get()) {
                keyboardManager.activeState.imeUiMode = ImeUiMode.TEXT
            }
        }
    }

    /**
     * Executes a backward delete on this editor's text. If a text selection is active, all
     * characters inside this selection will be removed, else only the left-most character from
     * the cursor's position.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun deleteBackwards(unit: OperationUnit): Boolean {
        val content = activeContent
        if (unit == OperationUnit.CHARACTERS) {
            if (phantomSpace.isActive && (content.currentWord.isValid || content.composing.isValid) && prefs.glide.immediateBackspaceDeletesWord.get()) {
                return deleteBackwards(OperationUnit.WORDS)
            }
        }
        autocorrectUndo.disarm()
        autoSpace.setInactive()
        phantomSpace.setInactive()
        if (content.selection.isValid) {
            val before = content.textBeforeSelection
            val cursor = content.selection.start
            tokenRewindTracker.onTextDeleted(
                reached = when {
                    content.selection.isSelectionMode -> cursor
                    unit == OperationUnit.WORDS -> cursor - (before.length - before.trimEnd().dropLastWhile { !it.isWhitespace() }.length)
                    else -> cursor - 1
                },
                cursor = content.selection.end,
                textBefore = before + content.selectedText,
            )
        }
        return if (content.selection.isSelectionMode) {
            commitText("")
        } else runBlocking {
            deleteAroundCursor(unit, OperationScope.BEFORE_CURSOR, n = 1)
        }
    }

    /**
     * Executes a backward delete on this editor's text. If a text selection is active, all
     * characters inside this selection will be removed, else only the left-most character from
     * the cursor's position.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun deleteForwards(unit: OperationUnit): Boolean {
        val content = activeContent
        autocorrectUndo.disarm()
        autoSpace.setInactive()
        phantomSpace.setInactive()
        return if (content.selection.isSelectionMode) {
            commitText("")
        } else runBlocking {
            deleteAroundCursor(unit, OperationScope.AFTER_CURSOR, n = 1)
        }
    }

    fun setSelectionSurrounding(n: Int, unit: OperationUnit, scope: OperationScope): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        val content = activeContent
        val selection = content.selection
        val safeEditorBounds = content.safeEditorBounds
        if (selection.isNotValid) return false
        when (scope) {
            OperationScope.BEFORE_CURSOR -> {
                if (n <= 0) {
                    return setSelection(selection.end, selection.end)
                }
                val textToAnalyze = content.text.substring(0, content.localSelection.end)
                val length = runBlocking {
                    when (unit) {
                        OperationUnit.CHARACTERS -> breakIterators.measureLastUChars(textToAnalyze, n)
                        OperationUnit.WORDS -> breakIterators.measureLastUWords(textToAnalyze, n)
                    }
                }
                return setSelection((selection.end - length).coerceAtLeast(safeEditorBounds.start), selection.end)
            }
            OperationScope.AFTER_CURSOR -> {
                if (n <= 0) {
                    return setSelection(selection.start, selection.start)
                }
                val textToAnalyze = content.text.substring(content.localSelection.start)
                val length = runBlocking {
                    when (unit) {
                        OperationUnit.CHARACTERS -> breakIterators.measureUChars(textToAnalyze, n)
                        OperationUnit.WORDS -> breakIterators.measureUWords(textToAnalyze, n)
                    }
                }
                return setSelection(selection.start, (selection.start + length).coerceAtMost(safeEditorBounds.end))
            }
        }
    }

    /**
     * Performs a cut command on this editor instance and adjusts both the cursor position and
     * composing region, if any.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun performClipboardCut(): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        val text = activeContent.selectedText.ifBlank { currentInputConnection()?.getSelectedText(0) }
        if (text != null) {
            clipboardManager.addNewPlaintext(text.toString())
        } else {
            scope.launch {
                appContext.showShortToast("Failed to retrieve selected text requested to cut: Either selection state is invalid or an error occurred within the input connection.")
            }
        }
        return deleteBackwards(OperationUnit.CHARACTERS)
    }

    /**
     * Performs a copy command on this editor instance and adjusts both the cursor position and
     * composing region, if any.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun performClipboardCopy(): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        val text = activeContent.selectedText.ifBlank { currentInputConnection()?.getSelectedText(0) }
        if (text != null) {
            clipboardManager.addNewPlaintext(text.toString())
        } else {
            scope.launch {
                appContext.showShortToast("Failed to retrieve selected text requested to copy: Either selection state is invalid or an error occurred within the input connection.")
            }
        }
        val activeSelection = activeContent.selection
        return setSelection(activeSelection.end, activeSelection.end)
    }

    /**
     * Performs a paste command on this editor instance and adjusts both the cursor position and
     * composing region, if any.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun performClipboardPaste(): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        return commitClipboardItem(clipboardManager.primaryClip).also { result ->
            if (!result) {
                scope.launch {
                    appContext.showShortToast("Failed to paste item.")
                }
            }
        }
    }

    /**
     * Performs a select all on this editor instance and adjusts both the cursor position and
     * composing region, if any.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun performClipboardSelectAll(): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        val ic = currentInputConnection() ?: return false
        ic.finishComposingText()
        return if (activeInfo.isRawInputEditor) {
            sendDownUpKeyEvent(KeyEvent.KEYCODE_A, meta(ctrl = true))
        } else {
            ic.performContextMenuAction(android.R.id.selectAll)
        }
    }

    /**
     * The full text the crypto-in-place actions operate on: the selection if
     * there is one, otherwise the entire field (read via getExtractedText so
     * long messages are not truncated by the cache). Empty when unavailable.
     */
    fun getCryptoSourceText(): String {
        val selected = activeContent.selectedText
        if (selected.isNotBlank()) return selected
        val ic = currentInputConnection() ?: return activeContent.text
        val extracted = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        return extracted?.text?.toString() ?: activeContent.text
    }

    /**
     * Replaces the crypto source (the selection, or the whole field if there
     * was none) with [newText], in one batch edit. Used by encrypt/decrypt in
     * place so ciphertext or plaintext lands exactly where the message was.
     */
    fun replaceCryptoSourceText(newText: String): Boolean {
        val ic = currentInputConnection() ?: return false
        autoSpace.setInactive()
        phantomSpace.setInactive()
        ic.beginBatchEdit()
        ic.finishComposingText()
        if (activeContent.selectedText.isBlank()) {
            ic.performContextMenuAction(android.R.id.selectAll)
        }
        val ok = ic.commitText(newText, 1)
        ic.endBatchEdit()
        return ok
    }

    /**
     * Performs an enter key press on the current input editor.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun performEnter(): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        return if (activeInfo.isRawInputEditor) {
            sendDownUpKeyEvent(KeyEvent.KEYCODE_ENTER)
        } else {
            commitText("\n")
        }
    }

    fun tryPerformEnterCommitRaw(): Boolean {
        return if (subtypeManager.activeSubtype.primaryLocale.language.startsWith("zh") && activeContent.composing.length > 0) {
            finalizeComposingText(activeContent.composingText)
        } else {
            false
        }
    }

    /**
     * Performs a given [action] on the current input editor.
     *
     * @param action The action to be performed on this editor instance.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun performEnterAction(action: ImeOptions.Action): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        val ic = currentInputConnection() ?: return false
        return ic.performEditorAction(action.toInt())
    }

    /**
     * Undoes the last action.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun performUndo(): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        return sendDownUpKeyEvent(KeyEvent.KEYCODE_Z, meta(ctrl = true))
    }

    /**
     * Redoes the last Undo action.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun performRedo(): Boolean {
        autoSpace.setInactive()
        phantomSpace.setInactive()
        return sendDownUpKeyEvent(KeyEvent.KEYCODE_Z, meta(ctrl = true, shift = true))
    }

    override fun reset() {
        super.reset()
        autoSpace.setInactive()
        phantomSpace.setInactive()
        massSelection.reset()
    }

    private fun PhantomSpaceState.determine(text: String, forceActive: Boolean = false): Boolean {
         val content = activeContent
         val selection = content.selection
         if (!(isActive || forceActive) || selection.isNotValid || selection.start <= 0 || text.isEmpty()) return false

         val isApostrophe = text.length == 1 && (text[0] == '\'' || text[0] == '’' || text[0] == '‘' || text[0] == '´' || text[0] == '`')
         if (isApostrophe) return false

         val textBefore = content.getTextBeforeCursor(1)
         if (textBefore.isNotEmpty()) {
             val lastChar = textBefore.last()
             if (lastChar == '\'' || lastChar == '’' || lastChar == '‘' || lastChar == '´' || lastChar == '`') {
                 return false
             }
         }

         val punctuationRule = nlpManager.getActivePunctuationRule()
         if (!subtypeManager.activeSubtype.primaryLocale.supportsAutoSpace) return false;
         return textBefore.isNotEmpty() &&
             endsWordForPhantomSpace(textBefore.last(), punctuationRule.symbolsPrecedingPhantomSpace) &&
             (punctuationRule.symbolsFollowingPhantomSpace.contains(text[0]) || text[0].isLetterOrDigit())
    }

    /**
     * The space the keyboard put in by itself, known by where it ends. It used
     * to be a flag that lived for one cursor update, and a tapped suggestion
     * or a corrected word causes two or three.
     */
    class AutoSpaceState {
        private var end = -1

        fun isActive(content: EditorContent): Boolean =
            end >= 0 && content.selection.isCursorMode && content.selection.start == end &&
                content.textBeforeSelection.endsWith(' ')

        fun setActive(end: Int) {
            this.end = end
        }

        fun setInactive() {
            end = -1
        }
    }

    class PhantomSpaceState {
        companion object {
            private const val F_IS_ACTIVE = 0x1
            private const val F_SHOW_COMPOSING_REGION = 0x2
            private const val F_STAY_ACTIVE_NEXT_UPDATE = 0x4
        }

        private val state = AtomicInteger(0)

        val isActive: Boolean
            get() = state.get() and F_IS_ACTIVE != 0

        val isInactive: Boolean
            get() = !isActive

        val showComposingRegion: Boolean
            get() = state.get() and F_SHOW_COMPOSING_REGION != 0

        fun setActive(
            showComposingRegion: Boolean,
            stayActiveNextUpdate: Boolean = true,
        ) {
            state.set(
                F_IS_ACTIVE
                    or (if (showComposingRegion) F_SHOW_COMPOSING_REGION else 0)
                    or (if (stayActiveNextUpdate) F_STAY_ACTIVE_NEXT_UPDATE else 0)
            )
        }

        fun setInactive() {
            state.set(0)
        }

        fun setInactiveFromUpdate() {
            state.updateAndGet { state ->
                if ((state and F_STAY_ACTIVE_NEXT_UPDATE) != 0) (state and F_STAY_ACTIVE_NEXT_UPDATE.inv()) else 0
            }
        }
    }

    inner class MassSelectionState {
        private val state = AtomicInteger(0)

        val isActive: Boolean
            get() = state.get() > 0

        val isInactive: Boolean
            get() = !isActive

        fun begin() {
            state.incrementAndGet()
        }

        fun end() {
            if (state.decrementAndGet() == 0) {
                // We need to emulate a selection update to update the content if mass selection has ended
                handleSelectionUpdate(EditorRange.Unspecified, activeContent.selection, EditorRange.Unspecified)
            }
        }

        fun reset() {
            state.set(0)
        }
    }
}

/**
 * Length of the two-token span a merged-word candidate replaces: the current
 * token, the whitespace gap, and the previous token ("shou kd" -> 7). Pure so
 * it is unit-testable; the merge candidate is only offered when both tokens
 * exist, but a missing previous token degrades to the current-token span.
 */
internal fun mergedTokenSpan(before: CharSequence, fragments: Int = 2): Int {
    var span = before.takeLastWhile { !it.isWhitespace() }.length
    var rest = before.dropLast(span)
    // Walk further fragments back; stop early (degrade gracefully) if the
    // text runs out of tokens.
    repeat((fragments - 1).coerceAtLeast(0)) {
        val gap = rest.takeLastWhile { it.isWhitespace() }
        val token = rest.dropLast(gap.length).takeLastWhile { !it.isWhitespace() }
        if (token.isEmpty()) return span
        span += gap.length + token.length
        rest = rest.dropLast(gap.length + token.length)
    }
    return span
}
