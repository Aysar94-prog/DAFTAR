package app.daftar.feature.backup

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal const val MAX_BACKUP_EMAIL_BYTES = 17L * 1024 * 1024

private val mailbox = Regex("[A-Za-z0-9.!#%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+")
internal fun validBackupMailbox(value: String): Boolean = value.length <= 254 && mailbox.matches(value) &&
    !value.startsWith('.') && ".." !in value && !value.substringBefore('@').endsWith('.')

/** Authenticated Gmail SMTP with TLS endpoint verification before sending credentials or data. */
internal class BackupEmail {
    class Rejected(val code: Int) : IOException()

    fun send(address: BackupMailAddress, password: CharArray, backup: SavedBackup, open: () -> InputStream,
        checkActive: () -> Unit) {
        require(validBackupMailbox(address.sender) && validBackupMailbox(address.recipient))
        require(backup.bytes in 1..MAX_BACKUP_EMAIL_BYTES)
        require(backup.name.matches(Regex("[a-zA-Z0-9.-]+")))
        Socket().use { connection ->
            connection.connect(InetSocketAddress(HOST, 465), 15_000)
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(connection, HOST, 465, true) as SSLSocket
            tls.use { socket ->
                socket.soTimeout = 30_000
                socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                socket.startHandshake()
                submit(BufferedInputStream(socket.inputStream), BufferedOutputStream(socket.outputStream),
                    address, password, backup, open, checkActive)
            }
        }
    }

    internal fun submit(input: InputStream, output: java.io.OutputStream, address: BackupMailAddress,
        password: CharArray, backup: SavedBackup, open: () -> InputStream, checkActive: () -> Unit) {
        fun line(value: String) { output.write(value.toByteArray(Charsets.US_ASCII)); output.write(CRLF) }
        fun reply(vararg expected: Int) {
            repeat(64) {
                var length = 0
                val head = CharArray(4)
                while (true) {
                    val next = input.read()
                    if (next == -1 || ++length > 2048) throw IOException()
                    if (next == 10) break
                    if (length <= head.size) head[length - 1] = next.toChar()
                }
                val code = String(head, 0, 3).toIntOrNull() ?: throw IOException()
                when (head[3]) {
                    '-' -> Unit
                    ' ' -> {
                        if (code !in expected) throw Rejected(code)
                        return
                    }
                    else -> throw IOException()
                }
            }
            throw IOException()
        }
        fun command(value: String, vararg expected: Int) {
            checkActive()
            line(value)
            output.flush()
            reply(*expected)
        }
        reply(220)
        command("EHLO localhost", 250)
        val user = address.sender.toByteArray(Charsets.US_ASCII)
        val auth = ByteArray(user.size + password.size + 2)
        user.copyInto(auth, 1)
        password.forEachIndexed { index, char -> auth[user.size + 2 + index] = char.code.toByte() }
        val token = try { Base64.getEncoder().encode(auth) } finally { auth.fill(0) }
        try {
            checkActive()
            output.write("AUTH PLAIN ".toByteArray(Charsets.US_ASCII))
            output.write(token)
            output.write(CRLF)
            output.flush()
            reply(235)
        } finally { token.fill(0) }
        command("MAIL FROM:<${address.sender}>", 250)
        command("RCPT TO:<${address.recipient}>", 250, 251)
        command("DATA", 354)
        val boundary = "daftar-${backup.name.removeSuffix(".daftar")}"
        line("From: <${address.sender}>")
        line("To: <${address.recipient}>")
        line("Subject: Daftar encrypted backup ${backup.day}")
        line("Date: ${ZonedDateTime.now().format(DateTimeFormatter.RFC_1123_DATE_TIME)}")
        line("Message-ID: <${backup.name}@daftar.local>")
        line("MIME-Version: 1.0")
        line("Content-Type: multipart/mixed; boundary=\"$boundary\"")
        line("")
        line("--$boundary")
        line("Content-Type: text/plain; charset=us-ascii")
        line("")
        line("Restore this encrypted file from Daftar using your backup passphrase.")
        line("--$boundary")
        line("Content-Type: application/octet-stream; name=\"${backup.name}\"")
        line("Content-Disposition: attachment; filename=\"${backup.name}\"")
        line("Content-Transfer-Encoding: base64")
        line("")
        open().buffered().use { source ->
            val chunk = ByteArray(57)
            var remaining = backup.bytes
            while (remaining > 0) {
                checkActive()
                val length = minOf(remaining, chunk.size.toLong()).toInt()
                var offset = 0
                while (offset < length) {
                    val read = source.read(chunk, offset, length - offset)
                    if (read <= 0) throw IOException()
                    offset += read
                }
                line(Base64.getEncoder().encodeToString(if (length == chunk.size) chunk else chunk.copyOf(length)))
                remaining -= length
            }
            if (source.read() != -1) throw IOException()
        }
        line("--$boundary--")
        command(".", 250)
        // Acceptance of DATA is the delivery checkpoint; a lost QUIT response does not undo it.
    }

    private companion object {
        const val HOST = "smtp.gmail.com"
        val CRLF = byteArrayOf(13, 10)
    }
}
