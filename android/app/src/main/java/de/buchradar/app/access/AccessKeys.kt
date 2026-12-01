package de.buchradar.app.access

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import de.buchradar.app.BuildConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Access values the app can use. Stored values are entered on the device under Einstellungen → Zugänge. */
enum class Access(val prefKey: String, val label: String, internal val buildValue: () -> String) {
    MOMOX("momox", "Momox-Token", { BuildConfig.MOMOX_API_TOKEN }),
    GOOGLE_BOOKS("google_books", "Google-Books-Schlüssel", { BuildConfig.GOOGLE_BOOKS_API_KEY }),
    EBAY_APP_ID("ebay_app_id", "eBay App ID", { BuildConfig.EBAY_APP_ID }),
    EBAY_CERT_ID("ebay_cert_id", "eBay Cert ID", { BuildConfig.EBAY_CERT_ID }),
    BOOKLOOKER("booklooker", "booklooker API-Key", { BuildConfig.BOOKLOOKER_API_KEY }),
}

fun Access.buildValueSet(): Boolean = buildValue().isNotBlank()

enum class AccessOrigin { DEVICE, BUILD, NONE }

/**
 * Pure rules for access values: a value saved on the device wins over the build value,
 * and no value ever leaves the app in a log line.
 */
object AccessRules {
    fun clean(value: String?): String? = value?.trim()?.takeIf(String::isNotEmpty)

    fun resolve(stored: String?, build: String): String = clean(stored) ?: build.trim()

    fun origin(stored: String?, build: String): AccessOrigin = when {
        clean(stored) != null -> AccessOrigin.DEVICE
        build.isNotBlank() -> AccessOrigin.BUILD
        else -> AccessOrigin.NONE
    }

    /** Replaces every known value (at least 4 characters, to avoid blanking ordinary words) in [text]. */
    fun redact(text: String, values: Collection<String>): String =
        values.map(String::trim).filter { it.length >= 4 }.distinct().sortedByDescending(String::length)
            .fold(text) { acc, value -> acc.replace(value, "•••") }
}

/** Encrypts a value; [open] returns null when the value can no longer be decrypted. */
interface AccessCipher {
    fun seal(plain: String): String
    fun open(sealed: String): String?
}

/** Storage of sealed values; kept separate from the Android preferences so the rules can be tested on the JVM. */
class AccessStore(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
    private val cipher: AccessCipher,
) {
    fun load(): Map<Access, String> = Access.entries.mapNotNull { access ->
        val sealed = read(access.prefKey) ?: return@mapNotNull null
        val plain = AccessRules.clean(cipher.open(sealed))
        if (plain == null) { write(access.prefKey, null); null } else access to plain
    }.toMap()

    fun save(access: Access, value: String?) {
        val clean = AccessRules.clean(value)
        write(access.prefKey, clean?.let(cipher::seal))
    }
}

/** AES-GCM with a key that never leaves the Android Keystore. */
private class KeystoreCipher : AccessCipher {
    private val alias = "buchradar_access"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return generator.generateKey()
    }

    override fun seal(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
    }

    override fun open(sealed: String): String? = runCatching {
        val (iv, data) = sealed.split(':', limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        String(cipher.doFinal(data), Charsets.UTF_8)
    }.getOrNull()
}

/**
 * Central access to API values. Device values live encrypted in their own preferences file,
 * which is excluded from backups and device transfer; without [init] only build values apply.
 */
object AccessKeys {
    const val PREFS = "buchradar_access"
    @Volatile private var stored: Map<Access, String> = emptyMap()
    @Volatile private var store: AccessStore? = null

    @Synchronized
    fun init(context: Context) {
        if (store != null) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val created = AccessStore(
            read = { prefs.getString(it, null) },
            write = { key, value -> prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() },
            cipher = KeystoreCipher(),
        )
        stored = runCatching { created.load() }.getOrDefault(emptyMap())
        store = created
    }

    fun get(access: Access): String = AccessRules.resolve(stored[access], access.buildValue())

    fun origin(access: Access): AccessOrigin = AccessRules.origin(stored[access], access.buildValue())

    @Synchronized
    fun save(context: Context, access: Access, value: String?) {
        init(context)
        val target = requireNotNull(store)
        target.save(access, value)
        stored = AccessRules.clean(value)?.let { stored + (access to it) } ?: (stored - access)
    }

    /** Text with every current value masked; used for every diagnostic line. */
    fun redact(text: String): String =
        AccessRules.redact(text, Access.entries.map(::get))
}
