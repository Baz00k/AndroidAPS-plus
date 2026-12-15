package app.aaps.pump.ypsopump.session

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals with an AES-GCM key that never leaves the Android Keystore: the IV, then the ciphertext and its tag. */
class AndroidKeyVault : KeyVault {

    override fun seal(key: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, keystoreKey()) }
        byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(key)
    } catch (_: GeneralSecurityException) {
        null
    }

    override fun open(sealed: ByteArray): ByteArray? = try {
        val ivSize = sealed.first().toInt()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: return null, GCMParameterSpec(TAG_BITS, sealed, 1, ivSize))
        cipher.doFinal(sealed, 1 + ivSize, sealed.size - 1 - ivSize)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? = keyStore().getKey(ALIAS, null) as? SecretKey

    private fun keystoreKey(): SecretKey = existingKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build()
        )
        generateKey()
    }

    private companion object {

        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "ypsopump_session_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val KEY_BITS = 256
    }
}
