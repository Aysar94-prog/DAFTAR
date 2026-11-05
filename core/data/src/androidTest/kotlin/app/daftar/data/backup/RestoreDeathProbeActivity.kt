package app.daftar.data.backup

import android.app.Activity
import android.os.Bundle
import android.os.Process
import androidx.room.Room
import app.daftar.data.attachment.AttachmentKeyset
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.attachment.StoreResult
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DbKeyProvider
import app.daftar.data.ops.FinancialOps
import app.daftar.data.ops.NewMovement
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.time.AppClock
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** External host starts each stage in a genuinely fresh process. No instrumentation runner is
 * attached while SIGKILL fires. Targets and keys belong exclusively to this test APK, never Daftar.
 */
class RestoreDeathProbeActivity : Activity() {
    private val base get() = File(noBackupFilesDir,"restore-death-probe")
    private val staging get() = File(noBackupFilesDir,"restore")
    private val result get() = File(filesDir,"restore-death-result")
    private val settings = JsonValue.obj("offset" to JsonValue.Num(7))
    private val documentId = "b877bb23-8fd9-4130-97bd-bbe46af6f717"
    private val clock = object : AppClock {
        override fun now() = Instant.parse("2026-10-15T00:00:00Z")
        override fun zone() = ZoneId.of("UTC")
    }
    private fun targets() = RestoreFileCommit.Targets(File(base,"live.db"),File(base,"db.key"),
        File(base,"attachments"),File(base,"attachments.key"))
    private fun report(text:String) {
        FileOutputStream(result).use {it.write("$text pid=${Process.myPid()}".toByteArray());it.fd.sync()}
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val action=intent.getStringExtra("stage") ?: error("stage required")
        val point=intent.getStringExtra("point") ?: "none"
        val old=intent.getBooleanExtra("old",true)
        Thread {
            try {
                when(action) {
                    "seed" -> {
                        check(base.deleteRecursively());check(staging.deleteRecursively());check(base.mkdirs())
                        if(old) makeCandidate(11).let { workspace ->
                            val t=targets()
                            check(workspace.databaseFile.renameTo(t.database));check(workspace.databaseKeyFile.renameTo(t.databaseKey))
                            check(workspace.attachmentsRoot.renameTo(t.attachments));check(workspace.attachmentKeyFile.renameTo(t.attachmentKey))
                            workspace.close()
                            for(suffix in listOf("-wal","-shm","-journal"))File(t.database.path+suffix).writeText("OLD_SIDECAR")
                        }
                        val candidate=makeCandidate(123456)
                        val commit=RestoreFileCommit(staging,targets(),faultInjector=fault(point))
                        commit.requestCandidate(candidate.root,settings)
                        report("SEEDED")
                    }
                    "crash" -> {
                        RestoreFileCommit(staging,targets(),faultInjector=fault(point)).recover(::applySettings)
                        error("fault not reached: $point")
                    }
                    "verify" -> {
                        val commit=RestoreFileCommit(staging,targets())
                        commit.recover(::applySettings)
                        commit.discardUnmarkedCandidates()
                        check(!commit.pending)
                        val before=point=="restore.commit.before_marker"
                        if(before) {
                            check(!commit.completed);check(!File(base,"settings").exists())
                            if(old) for(suffix in listOf("-wal","-shm","-journal")) {
                                val f=File(targets().database.path+suffix);check(f.readText()=="OLD_SIDECAR");check(f.delete())
                            }
                        } else {
                            check(commit.completed);check(File(base,"settings").readText()==settings.toJson())
                            for(suffix in listOf("-wal","-shm","-journal"))check(!File(targets().database.path+suffix).exists())
                        }
                        if(!before || old) verifyEncrypted(if(before)11 else 123456)
                        else targets().let {check(!it.database.exists()&&!it.databaseKey.exists()&&!it.attachments.exists()&&!it.attachmentKey.exists())}
                        check(staging.listFiles().orEmpty().none {it.isDirectory})
                        check(!commit.recover {error("settings applied twice")})
                        commit.acknowledgeCompletion();check(!commit.completed)
                        report("PASS $point old=$old")
                    }
                    else -> error("unknown stage")
                }
            } catch(failure:Throwable) {report("FAIL ${failure.stackTraceToString()}")}
            runOnUiThread {finish()}
        }.start()
    }
    private fun fault(point:String):(String)->Unit = {at -> if(at==point) {
        report("KILLED $point")
        Process.killProcess(Process.myPid())
        error("SIGKILL returned")
    }}
    private fun applySettings(value:JsonValue) {
        check(value==settings)
        FileOutputStream(File(base,"settings")).use {it.write(value.toJson().toByteArray());it.fd.sync()}
    }
    private fun makeCandidate(amount:Long):RestoreWorkspace = runBlocking {
        val workspace=RestoreWorkspace.create(this@RestoreDeathProbeActivity)
        RestoreCandidate.create(this@RestoreDeathProbeActivity,workspace).use {candidate ->
            AppDatabase.SchemaCallback.onCreate(candidate.database.openHelper.writableDatabase)
            val ops=FinancialOps(candidate.database,clock)
            ops.enableCurrency(Currency.JOD,true)
            check(ops.recordMovement("UI:death-probe-$amount",NewMovement(Direction.IN,Classification.INCOME,
                "sys.income.salary",Money(amount,Currency.JOD),clock.today())) is Outcome.Ok)
            candidate.attachments.write(documentId,ByteArrayInputStream("DOCUMENT:$amount".toByteArray()))
            candidate.database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                check(it.moveToFirst()&&it.getInt(0)==0)
            }
        }
        workspace
    }
    private fun verifyEncrypted(amount:Long) {
        System.loadLibrary("sqlcipher")
        val t=targets();val wrapper=KeystoreWrapper()
        val key=(DbKeyProvider(wrapper,t.databaseKey,t.database).passphrase() as SecureResult.Success).value
        val database=Room.databaseBuilder(this,AppDatabase::class.java,t.database.path)
            .openHelperFactory(SupportOpenHelperFactory(app.daftar.data.db.SqlCipherKey.raw(key))).addCallback(AppDatabase.SchemaCallback).build()
        try {
            database.openHelper.readableDatabase.query("SELECT amount_minor FROM money_movement").use {
                check(it.moveToFirst()&&it.getLong(0)==amount&&!it.moveToNext())
            }
            database.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use {check(!it.moveToFirst())}
            val aead=(AttachmentKeyset(wrapper,t.attachmentKey){true}.streamingAead() as SecureResult.Success).value
            val bytes="DOCUMENT:$amount".toByteArray()
            val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
            check(PrivateFileStore(t.attachments,aead).verifyStored(documentId,bytes.size.toLong(),digest) is StoreResult.Ok)
        } finally {database.close();key.fill(0)}
    }
}
