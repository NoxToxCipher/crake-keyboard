/*
 * Copyright (C) 2026 The CrakeBoard Contributors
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

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES/GCM sealing for the learned-state blobs. Pure crypto lives here with
 * the key INJECTED, so the algorithm is unit-testable on the JVM; only
 * [LearnedStateStore] talks to the Android Keystore.
 *
 * Wire format: 12-byte random IV || GCM ciphertext+tag. The format label is
 * bound as AAD so a sealed blob cannot be replayed as some other file kind.
 */
object CrakeCrypto {
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    fun seal(key: SecretKey, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad)
        val iv = cipher.iv
        check(iv.size == IV_LEN) { "unexpected IV length ${iv.size}" }
        return iv + cipher.doFinal(plaintext)
    }

    /** Returns null for anything that does not authenticate. */
    fun unseal(key: SecretKey, sealed: ByteArray, aad: ByteArray): ByteArray? {
        if (sealed.size <= IV_LEN) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_LEN))
            cipher.updateAAD(aad)
            cipher.doFinal(sealed, IV_LEN, sealed.size - IV_LEN)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Persistence for learned-state blobs, sealed with a hardware-backed
 * Android Keystore key (generated on first use, never leaves the device).
 *
 * Legacy migration: iteration-18 builds wrote plaintext files. On load,
 * the sealed file wins; if only the legacy plaintext exists it is read
 * once, and the next save writes sealed and deletes the plaintext.
 */
class LearnedStateStore(
    private val filesDir: File,
    private val name: String,
    private val key: (create: Boolean) -> SecretKey? = ::keystoreKey,
) {
    private val sealedFile get() = File(filesDir, "$name.enc")
    private val legacyFile get() = File(filesDir, name)
    private val aad get() = "crake-$name-v1".toByteArray()

    private var isRestored = false
    private var failures = 0

    /** @throws Exception if there is a file and it cannot be opened, which is not the same as having none. */
    @Synchronized
    fun load(): ByteArray? {
        if (sealedFile.exists()) {
            val key = checkNotNull(key(false)) { "no key for $name" }
            return checkNotNull(CrakeCrypto.unseal(key, sealedFile.readBytes(), aad)) { "$name does not open" }
        }
        return if (legacyFile.exists()) legacyFile.readBytes() else null
    }

    /**
     * Hands what was saved to [import], which answers below zero to refuse it.
     * A keystore that is busy for a moment looks like a file that does not
     * open, so that gets several tries. After them, and for a refused file,
     * learning starts afresh and the old file is kept under another name.
     *
     * @return whether it is safe to save. Until then a save would put next to
     *  nothing in place of everything.
     */
    @Synchronized
    fun restore(import: (ByteArray) -> Int): Boolean {
        if (isRestored) return true
        try {
            load()?.let { if (import(it) < 0) setAside() }
            isRestored = true
        } catch (_: Exception) {
            if (++failures >= MAX_TRIES) {
                setAside()
                isRestored = true
            }
        }
        return isRestored
    }

    private fun setAside() {
        val file = if (sealedFile.exists()) sealedFile else legacyFile
        try {
            Files.move(file.toPath(), File(filesDir, "$name.unreadable").toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            // Never let persistence failures reach the typing path.
        }
    }

    @Synchronized
    fun save(data: ByteArray) {
        try {
            // Written beside the old file and swapped in whole, so that being
            // stopped half way through leaves the old one instead of neither.
            val fresh = File(filesDir, "$name.enc.tmp")
            FileOutputStream(fresh).use {
                it.write(CrakeCrypto.seal(checkNotNull(key(true)), data, aad))
                it.fd.sync()
            }
            Files.move(
                fresh.toPath(), sealedFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
            )
            if (legacyFile.exists()) {
                legacyFile.delete()
            }
        } catch (_: Exception) {
            // Never let persistence failures reach the typing path.
        }
    }

    companion object {
        const val MAX_TRIES = 5
    }
}

private const val KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "crake_learned_state"

/** Makes a key only to save with: a new one opens nothing that was saved before. */
private fun keystoreKey(create: Boolean): SecretKey? {
    val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    if (!create) return null
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
    generator.init(
        KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
    )
    return generator.generateKey()
}
