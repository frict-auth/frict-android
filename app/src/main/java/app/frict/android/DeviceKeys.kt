package app.frict.android

import android.hardware.biometrics.BiometricManager.Authenticators
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

private const val KEYSTORE = "AndroidKeyStore"

/**
 * What unlocks the approval_key, fixed when the key is made: changing it means enrolling
 * again. [keyAuthTypes] are the key's KeyProperties.AUTH_* types; [promptAuthenticators]
 * are the BiometricPrompt's, which must accept exactly those.
 */
enum class UnlockMode(val keyAuthTypes: Int, val promptAuthenticators: Int) {
    FINGERPRINT_OR_SCREEN_LOCK(
        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
        Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL,
    ),
    FINGERPRINT_ONLY(KeyProperties.AUTH_BIOMETRIC_STRONG, Authenticators.BIOMETRIC_STRONG),
    ;

    /** The platform rejects a negative button on a prompt that offers the screen lock. */
    val promptHasBackButton get() = promptAuthenticators and Authenticators.DEVICE_CREDENTIAL == 0
}

/** A new device_key and approval_key: public keys as SPKI DER, attestation chains leaf first. */
class EnrollmentKeys(
    val deviceKey: ByteArray,
    val approvalKey: ByteArray,
    val deviceKeyAttestation: List<ByteArray>,
    val approvalKeyAttestation: List<ByteArray>,
    val deviceSigner: Signer,
)

/**
 * Makes both keys at [aliases], replacing any there, with attestations that carry
 * [attestationChallenge]; [mode] unlocks the approval_key.
 */
fun interface KeyMaker {
    fun create(aliases: KeyAliases, attestationChallenge: ByteArray, mode: UnlockMode): EnrollmentKeys
}

fun deviceKeySpec(alias: String, attestationChallenge: ByteArray, strongBox: Boolean): KeyGenParameterSpec =
    p256SigningSpec(alias, attestationChallenge, strongBox).build()

fun approvalKeySpec(alias: String, attestationChallenge: ByteArray, strongBox: Boolean, mode: UnlockMode): KeyGenParameterSpec =
    p256SigningSpec(alias, attestationChallenge, strongBox)
        .setUserAuthenticationRequired(true)
        .setUserAuthenticationParameters(0, mode.keyAuthTypes)
        .setInvalidatedByBiometricEnrollment(true)
        .build()

private fun p256SigningSpec(alias: String, attestationChallenge: ByteArray, strongBox: Boolean) =
    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        .setDigests(KeyProperties.DIGEST_SHA256)
        .setAttestationChallenge(attestationChallenge)
        .setIsStrongBoxBacked(strongBox)

/** Android Keystore keys, in StrongBox when [hasStrongBox] and it has room, else in the TEE. */
class KeystoreKeyMaker(private val hasStrongBox: Boolean) : KeyMaker {
    override fun create(aliases: KeyAliases, attestationChallenge: ByteArray, mode: UnlockMode): EnrollmentKeys {
        val (device, approval) = aliases
        generate(deviceKeySpec(device, attestationChallenge, hasStrongBox), deviceKeySpec(device, attestationChallenge, false))
        generate(
            approvalKeySpec(approval, attestationChallenge, hasStrongBox, mode),
            approvalKeySpec(approval, attestationChallenge, false, mode),
        )
        val keys = keyStore()
        val chain = { alias: String -> keys.getCertificateChain(alias).map { it.encoded } }
        return EnrollmentKeys(
            deviceKey = keys.getCertificate(device).publicKey.encoded,
            approvalKey = keys.getCertificate(approval).publicKey.encoded,
            deviceKeyAttestation = chain(device),
            approvalKeyAttestation = chain(approval),
            deviceSigner = keystoreSigner(device),
        )
    }

    private fun generate(spec: KeyGenParameterSpec, teeSpec: KeyGenParameterSpec) {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
        try {
            generator.initialize(spec)
            generator.generateKeyPair()
        } catch (_: StrongBoxUnavailableException) {
            generator.initialize(teeSpec)
            generator.generateKeyPair()
        }
    }
}

/** Which key Android invalidated or deleted; worst last. */
enum class LostKey { APPROVAL_KEY, DEVICE_KEY }

/** [key] is gone from Keystore or permanently invalidated: only enrolling again fixes it. */
class KeyLostException(val key: LostKey, cause: Throwable? = null) : Exception("the ${key.name.lowercase()} is gone", cause)

fun keystoreSigner(alias: String) = Signer { data ->
    Signature.getInstance("SHA256withECDSA").run {
        initSignOrLost(alias, LostKey.DEVICE_KEY)
        update(data)
        sign()
    }
}

/**
 * A Signature over the approval_key for a BiometricPrompt CryptoObject. Keystore lets it
 * sign once, and only after that prompt succeeds.
 */
fun approvalSignature(alias: String): Signature = Signature.getInstance("SHA256withECDSA").apply {
    initSignOrLost(alias, LostKey.APPROVAL_KEY)
}

/** The approval_key at [alias] if Keystore lost it, else null; an unusable Keystore throws. */
fun lostApprovalKey(alias: String): LostKey? = try {
    approvalSignature(alias)
    null
} catch (e: KeyLostException) {
    e.key
}

private fun Signature.initSignOrLost(alias: String, key: LostKey) {
    val privateKey = keyStore().getKey(alias, null) as PrivateKey? ?: throw KeyLostException(key)
    try {
        initSign(privateKey)
    } catch (e: KeyPermanentlyInvalidatedException) {
        throw KeyLostException(key, e)
    }
}

/** Signs once with an authenticated [Signature], such as a BiometricPrompt result's. */
fun Signature.asSigner() = Signer { data ->
    update(data)
    sign()
}

fun deleteKeys(aliases: KeyAliases) {
    deleteKey(aliases.device)
    deleteKey(aliases.approval)
}

fun deleteKey(alias: String) = keyStore().deleteEntry(alias)

private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
