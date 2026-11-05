package app.daftar.data.db

import android.database.sqlite.SQLiteException
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** A wrapped random 256-bit key is already key material, not a human password needing a KDF.
 * SQLCipher's documented blob syntax avoids deriving it again for every pooled connection.
 * The original wrapped bytes/fingerprint stay unchanged. Never log either representation.
 */
object SqlCipherKey {
    fun raw(key: ByteArray): ByteArray {
        require(key.size == 32)
        val hex = "0123456789abcdef"
        return ByteArray(67).also { encoded ->
            encoded[0] = 'x'.code.toByte(); encoded[1] = '\''.code.toByte(); encoded[66] = '\''.code.toByte()
            key.forEachIndexed { index, byte ->
                val value = byte.toInt() and 255
                encoded[2 + index * 2] = hex[value ushr 4].code.toByte()
                encoded[3 + index * 2] = hex[value and 15].code.toByte()
            }
        }
    }

    /** No CREATE flag, no destructive corruption handler. Legacy conversion happens only after
     * authenticating the existing database with its original key. SQLCipher rekey is atomic;
     * retry detects either complete encoding, without an independently committed format marker.
     */
    internal fun openCompatible(path: String, key: ByteArray, flags: Int,
        faultInjector: (String) -> Unit = {}): SQLiteDatabase {
        val raw = raw(key)
        try {
            return open(path, raw, flags)
        } catch (_: SQLiteException) {
            // A legacy database uses the same random bytes as a passphrase. Wrong keys/corruption
            // must fail here, before checkpoint/rekey; neither attempt deletes the original file.
            open(path, key, SQLiteDatabase.OPEN_READWRITE).use { legacy ->
                legacy.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                    check(it.moveToFirst() && it.getInt(0) == 0) { "Legacy key checkpoint busy" }
                }
                faultInjector("cipher.rekey.before")
                legacy.changePassword(raw)
                faultInjector("cipher.rekey.after")
            }
            return open(path, raw, flags)
        }
    }

    private fun open(path: String, key: ByteArray, flags: Int): SQLiteDatabase {
        val db = SQLiteDatabase.openDatabase(path, key, null, flags,
            DatabaseErrorHandler { _, error -> throw error }, null)
        try {
            db.version // force authentication even if the driver defers its first page read
            return db
        } catch (failure: Exception) {
            db.close()
            throw failure
        }
    }
}
