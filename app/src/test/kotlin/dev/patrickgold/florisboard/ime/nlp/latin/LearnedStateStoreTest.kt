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

package dev.patrickgold.florisboard.ime.nlp.latin

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Files
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class LearnedStateStoreTest : FunSpec({
    val key = SecretKeySpec(ByteArray(32) { 7 }, "AES")
    fun store(dir: File, key: (Boolean) -> SecretKey?) = LearnedStateStore(dir, "crake_learned.crkl", key)

    test("what was saved comes back, the latest save first") {
        val dir = Files.createTempDirectory("learned").toFile()
        val store = store(dir) { key }
        store.load() shouldBe null
        store.save("beetle".toByteArray())
        store.save("beetle galah".toByteArray())
        store.load()?.decodeToString() shouldBe "beetle galah"
        dir.list()?.toList() shouldBe listOf("crake_learned.crkl.enc")
    }

    test("a save that fails half way leaves the last good one") {
        val dir = Files.createTempDirectory("learned").toFile()
        store(dir) { key }.save("beetle".toByteArray())
        store(dir) { error("keystore busy") }.save("half a file".toByteArray())
        store(dir) { key }.load()?.decodeToString() shouldBe "beetle"
    }

    test("a keystore that is busy for a moment costs nothing") {
        val dir = Files.createTempDirectory("learned").toFile()
        store(dir) { key }.save("beetle".toByteArray())
        var isBusy = true
        var got = ""
        val store = store(dir) { if (isBusy) error("keystore busy") else key }
        store.restore { got = it.decodeToString(); 1 } shouldBe false
        got shouldBe ""
        isBusy = false
        store.restore { got = it.decodeToString(); 1 } shouldBe true
        got shouldBe "beetle"
        // Only once: what was forgotten since must not come back.
        store.restore { error("asked again") } shouldBe true
    }

    test("a file that never opens is kept, and learning starts afresh") {
        val dir = Files.createTempDirectory("learned").toFile()
        store(dir) { key }.save("beetle".toByteArray())
        val created = SecretKeySpec(ByteArray(32) { 9 }, "AES")
        var made = false
        val store = store(dir) { create -> if (create) made = true; created.takeIf { made } }
        repeat(LearnedStateStore.MAX_TRIES - 1) { store.restore { 1 } shouldBe false }
        store.restore { 1 } shouldBe true
        store.save("galah".toByteArray())
        store.load()?.decodeToString() shouldBe "galah"
        dir.list()?.sorted() shouldBe listOf("crake_learned.crkl.enc", "crake_learned.crkl.unreadable")
    }

    test("a file the engine refuses is kept too") {
        val dir = Files.createTempDirectory("learned").toFile()
        store(dir) { key }.save("newer format".toByteArray())
        store(dir) { key }.restore { -1 } shouldBe true
        dir.list()?.toList() shouldBe listOf("crake_learned.crkl.unreadable")
    }

    test("nothing saved yet is not a failure") {
        val dir = Files.createTempDirectory("learned").toFile()
        store(dir) { null }.restore { error("nothing to import") } shouldBe true
    }
})
