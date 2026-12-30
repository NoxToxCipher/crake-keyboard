package dev.patrickgold.florisboard.ime.nlp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PreviousWordTest : FunSpec({
    test("a word is itself, whatever apostrophe it was typed with") {
        for ((before, word) in listOf(
            "see you " to "you",
            "I don't " to "don't",
            "I don’t " to "don't",
            "Aoife " to "Aoife",
            "he said 'no' " to "no",
            "you" to "you",
        )) withClue(before) { previousWord(before) shouldBe word }
    }

    test("a sentence starts after nothing, a full stop or a new line") {
        for (before in listOf("", "  ", "Done. ", "Really?! ", "(yes.) ", "\"Hello.\" ", "well… ", "milk\n", "milk \n ")) {
            withClue(before) { previousWord(before) shouldBe "" }
        }
    }

    test("a comma, a number or an emoji is still mid-sentence") {
        for (before in listOf("well, ", "at 5 ", "lol 😂 ", "(yes) and (no) ", "a - ")) {
            withClue(before) { previousWord(before) shouldBe "," }
        }
    }
})
