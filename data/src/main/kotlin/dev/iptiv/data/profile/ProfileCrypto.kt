package dev.iptiv.data.profile

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-256-GCM with a key that never leaves the Android Keystore. */
internal class KeystoreCipher(private val alias: String = "iptiv.profiles.v1") {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    fun decrypt(blob: ByteArray): ByteArray {
        val ivSize = blob[0].toInt()
        if (ivSize <= 0 || blob.size <= 1 + ivSize) throw GeneralSecurityException("truncated blob")
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 1, ivSize))
        }
        return cipher.doFinal(blob, 1 + ivSize, blob.size - 1 - ivSize)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/** Profiles are serialised to JSON and encrypted as one blob; nothing is stored in clear text. */
internal class ProfileStateSerializer(private val cipher: KeystoreCipher) : Serializer<ProfileState> {
    override val defaultValue: ProfileState = ProfileState()

    override suspend fun readFrom(input: InputStream): ProfileState {
        val blob = input.readBytes()
        if (blob.isEmpty()) return defaultValue
        return try {
            json.decodeFromString(ProfileState.serializer(), cipher.decrypt(blob).decodeToString())
        } catch (e: GeneralSecurityException) {
            throw CorruptionException("Stored profiles can not be decrypted", e)
        } catch (e: SerializationException) {
            throw CorruptionException("Stored profiles can not be read", e)
        }
    }

    override suspend fun writeTo(t: ProfileState, output: OutputStream) {
        output.write(cipher.encrypt(json.encodeToString(ProfileState.serializer(), t).encodeToByteArray()))
    }

    private companion object {
        /** A field a newer build added must not make this one throw the sign-in away. */
        val json = Json { ignoreUnknownKeys = true }
    }
}
