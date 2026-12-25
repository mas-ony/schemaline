package app.schemaline.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import app.schemaline.tds.Encrypt
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A server that the user saved. [secret] is the password, sealed by the [Vault]; null when it is to be asked for. [pin]
 * is the one certificate that the user has accepted for it.
 */
@Serializable
data class Server(
    val id: String, val name: String = "", val address: String = "", val user: String = "", val secret: String? = null, val database: String = "",
    val encrypt: Encrypt = Encrypt.MANDATORY, val trust: Boolean = false, val certificate: String = "", val pin: String = "", val readOnly: Boolean = false, val seconds: Int = 30,
    val group: String? = null, val used: Long = 0,
) {
    val title get() = name.ifEmpty { address }
}

@Serializable
data class Group(val id: String, val name: String, val color: Int = 0)

/**
 * An open query or notebook. Its text is in a file of its own. [uri] is the file outside the app that it came from, and
 * [saved] tells the text that was last safe there, so that closing asks only when something would be lost.
 */
@Serializable
data class Draft(val id: String, val title: String, val notebook: Boolean = false, val server: String? = null, val database: String = "", val uri: String? = null, val saved: Int = 0)

enum class Theme { SYSTEM, LIGHT, DARK }

@Serializable
data class Settings(val theme: Theme = Theme.SYSTEM, val size: Int = 14, val wrap: Boolean = false)

@Serializable
data class Saved(val servers: List<Server> = emptyList(), val groups: List<Group> = emptyList(), val drafts: List<Draft> = emptyList(), val settings: Settings = Settings())

/** What the app remembers, in its own folder. [failed] hears when the phone has no room for a change, which then holds only until the app closes. */
class Store(private val folder: File, private val failed: (IOException) -> Unit = { throw it }) {
    private val file = AtomicFile(File(folder.apply { mkdirs() }, "saved.json"))
    val saved = MutableStateFlow(read())

    private fun read(): Saved = try {
        FORM.decodeFromString<Saved>(file.readFully().decodeToString())
    } catch (_: java.io.FileNotFoundException) {
        Saved()
    } catch (_: IllegalArgumentException) {
        // It cannot be read any more, but somebody may still get something out of it.
        file.baseFile.copyTo(File(folder, "saved-broken.json"), overwrite = true)
        Saved()
    }

    @Synchronized
    fun change(work: Saved.() -> Saved) {
        saved.update(work)
        try {
            file.put(FORM.encodeToString(saved.value))
        } catch (e: IOException) {
            failed(e)
        }
    }

    fun change(draft: Draft) = change { copy(drafts = if (drafts.any { it.id == draft.id }) drafts.map { if (it.id == draft.id) draft else it } else drafts + draft) }
    fun change(server: Server) = change { copy(servers = servers.filter { it.id != server.id } + server) }

    private fun text(id: String) = AtomicFile(File(folder, "$id.txt"))
    fun read(id: String): String = try { text(id).readFully().decodeToString() } catch (_: java.io.FileNotFoundException) { "" }
    fun write(id: String, text: String) = text(id).put(text)
    fun forget(id: String) {
        text(id).delete()
        change { copy(drafts = drafts.filter { it.id != id }) }
    }

    private companion object {
        val FORM = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        /** Puts the new content in the place of the old at once, so that a crash cannot leave half of it. */
        fun AtomicFile.put(text: String) {
            val out = startWrite()
            try {
                out.write(text.toByteArray())
                finishWrite(out)
            } catch (e: IOException) {
                failWrite(out)
                throw e
            }
        }
    }
}

/** Encrypts passwords with a key that never leaves the secure hardware of the phone. */
class Vault(private val key: () -> SecretKey = ::phoneKey) {
    fun seal(text: String): String {
        val cipher = Cipher.getInstance(FORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    /** Null when the phone has lost the key, for example after it was moved to another one. Then the user is asked again. */
    fun open(sealed: String): String? = try {
        val data = Base64.decode(sealed, Base64.NO_WRAP)
        Cipher.getInstance(FORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12)) }.doFinal(data, 12, data.size - 12).decodeToString()
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        const val FORM = "AES/GCM/NoPadding"
        const val NAME = "passwords"

        fun phoneKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            return store.getKey(NAME, null) as SecretKey? ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        }
    }
}

/** Reads what people copy from other programs: `Server=...;Database=...;User Id=...;Password=...`. The password comes apart. */
fun parseConnection(text: String): Pair<Server, String?>? {
    val parts = Regex("""\s*([^=;]+?)\s*=\s*(?:"((?:[^"]|"")*)"|'((?:[^']|'')*)'|([^;]*))\s*(?:;|$)""").findAll(text).associate { m ->
        val (name, double, single, bare) = m.destructured
        name.lowercase().replace(" ", "") to (double.replace("\"\"", "\"") + single.replace("''", "'") + bare.trim())
    }
    fun find(vararg names: String) = names.firstNotNullOfOrNull { parts[it] }
    fun yes(value: String?) = value != null && value.lowercase() in setOf("true", "yes")
    val address = find("server", "datasource", "address", "addr", "networkaddress") ?: return null
    val encrypt = find("encrypt")?.lowercase()
    return Server(
        "", address = address, user = find("userid", "uid", "user").orEmpty(), database = find("database", "initialcatalog").orEmpty(),
        encrypt = when (encrypt) { "strict" -> Encrypt.STRICT; "false", "no", "optional" -> Encrypt.OPTIONAL; else -> Encrypt.MANDATORY },
        trust = yes(find("trustservercertificate")), certificate = find("hostnameincertificate").orEmpty(),
        readOnly = find("applicationintent")?.lowercase() == "readonly", seconds = find("connecttimeout", "connectiontimeout", "timeout")?.toIntOrNull()?.coerceIn(5, 300) ?: 30,
    ) to find("password", "pwd")
}
