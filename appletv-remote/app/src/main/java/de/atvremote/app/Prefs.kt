package de.atvremote.app

import android.content.Context
import android.os.Build
import de.atvremote.protocol.AtvCredentials
import de.atvremote.protocol.Identity
import kotlin.random.Random

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
private fun String.unhex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("atv_remote", Context.MODE_PRIVATE)

    var deviceName: String
        get() = sp.getString("device_name", null) ?: defaultName()
        set(v) = sp.edit().putString("device_name", v.trim().ifEmpty { defaultName() }).apply()

    private fun defaultName(): String {
        val model = Build.MODEL ?: "Android"
        val brand = Build.MANUFACTURER?.replaceFirstChar { it.uppercase() } ?: ""
        return if (model.startsWith(brand, true)) model else "$brand $model".trim()
    }

    val identity: Identity
        get() {
            val id = sp.getString("pairing_id", null)
            val seed = sp.getString("seed", null)
            if (id != null && seed != null) return Identity(id, seed.unhex())
            val fresh = Identity.create()
            sp.edit().putString("pairing_id", fresh.pairingId).putString("seed", fresh.seed.hex()).apply()
            return fresh
        }

    /** Creates a new identity, so the Apple TV sees a brand-new device (e.g. after renaming). */
    fun resetIdentity() {
        sp.edit().remove("pairing_id").remove("seed").apply()
        sp.all.keys.filter { it.startsWith("aircred_") }.forEach { k -> sp.edit().remove(k).apply() }
        pairedKeys().forEach { forget(it) }
    }

    fun credentials(key: String): AtvCredentials? {
        val v = sp.getString("cred_$key", null) ?: return null
        val parts = v.split(":")
        if (parts.size != 2) return null
        return AtvCredentials(parts[0].unhex(), parts[1].unhex())
    }

    fun saveCredentials(device: AtvDevice, c: AtvCredentials) {
        sp.edit()
            .putString("cred_${device.key}", "${c.atvId.hex()}:${c.atvLtpk.hex()}")
            .putString("paired_name_${device.key}", deviceName)
            .apply()
    }

    fun airplayCredentials(key: String): AtvCredentials? {
        val v = sp.getString("aircred_$key", null) ?: return null
        val parts = v.split(":")
        return if (parts.size == 2) AtvCredentials(parts[0].unhex(), parts[1].unhex()) else null
    }

    fun saveAirplayCredentials(key: String, c: AtvCredentials) {
        sp.edit().putString("aircred_$key", "${c.atvId.hex()}:${c.atvLtpk.hex()}").apply()
    }

    fun forgetAirplay(key: String) = sp.edit().remove("aircred_$key").apply()

    fun pairedAs(key: String): String? = sp.getString("paired_name_$key", null)

    fun forget(key: String) {
        sp.edit().remove("cred_$key").remove("paired_name_$key").remove("aircred_$key").apply()
        if (lastDevice?.key == key) lastDevice = null
    }

    fun pairedKeys(): List<String> =
        sp.all.keys.filter { it.startsWith("cred_") }.map { it.removePrefix("cred_") }.sorted()

    var lastDevice: AtvDevice?
        get() {
            val name = sp.getString("last_name", null) ?: return null
            val host = sp.getString("last_host", null) ?: return null
            return AtvDevice(name, host, sp.getInt("last_port", 0), sp.getString("last_model", "") ?: "")
        }
        set(d) {
            val e = sp.edit()
            if (d == null) e.remove("last_name").remove("last_host").remove("last_port").remove("last_model")
            else e.putString("last_name", d.name).putString("last_host", d.host).putInt("last_port", d.port)
                .putString("last_model", d.model)
            e.apply()
        }

    var mode: String
        get() = sp.getString("mode", "wifi") ?: "wifi"
        set(v) = sp.edit().putString("mode", v).apply()

    var irRemoteId: Int
        get() {
            val v = sp.getInt("ir_id", -1)
            if (v >= 0) return v
            val r = Random.nextInt(1, 255)
            sp.edit().putInt("ir_id", r).apply()
            return r
        }
        set(v) = sp.edit().putInt("ir_id", v.coerceIn(0, 255)).apply()

    var irAluminium: Boolean
        get() = sp.getBoolean("ir_alu", true)
        set(v) = sp.edit().putBoolean("ir_alu", v).apply()

    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit().putBoolean("haptics", v).apply()
}
