package app.daftar.data.backup

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.attachment.StoreResult
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DocumentEntity
import app.daftar.data.ops.FinancialOps
import app.daftar.data.ops.NewMovement
import app.daftar.data.repository.LedgerRepository
import app.daftar.domain.Outcome
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.time.AppClock
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.json.JSONObject

/** Explicit host-run workload; never runs during the ordinary compatibility/full suite.
 * Measures export+verification and complete prepare (decrypt, SQLCipher, re-encryption,
 * invariant/digest verification). Atomic activation is covered separately, not timed here.
 */
internal object LargeRestoreMeasurement {
    fun run(context: Context, database: AppDatabase, store: PrivateFileStore, clock: AppClock, phrase: CharArray) = runBlocking {
        val output = File(context.getExternalFilesDir(null), "large-restore-measurement.json")
        check(!output.exists()) { "Pull and remove the previous measurement before repeating" }
        val backup = File(context.cacheDir, "large-measurement.daftar")
        val report = JSONObject().put("status", "started")
            .put("model", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
            .put("totalDeviceRamBytes", android.app.ActivityManager.MemoryInfo().also {
                (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(it)
            }.totalMem)
            .put("scope", "export+post-write verification; restore preparation; no activation/UI timing")
            .put("attachmentBytes", 1_500_000_000L).put("documents", 500).put("movements", 10_000)
        fun save() { output.writeText(report.toString(2)) }
        save()
        try {
            check(context.cacheDir.usableSpace > 5_000_000_000L) { "Need >5GB free for source, backup and candidate" }
            val ops = FinancialOps(database, clock)
            val existing = database.openHelper.readableDatabase.query("SELECT count(*) FROM money_movement").use {
                it.moveToFirst(); it.getInt(0)
            }
            repeat(10_000 - existing) { index ->
                check(ops.recordMovement("UI:${UUID.randomUUID()}", NewMovement(Direction.IN,
                    Classification.INCOME, "sys.income.salary", Money(index.toLong() + 1, Currency.JOD),
                    clock.today())) is Outcome.Ok)
            }
            repeat(500) { index ->
                // A small PRNG block, repeatedly refreshed; no giant buffer or plaintext file.
                RandomBytes(3_000_000L, index.toLong()).use { stream ->
                    val staged = (store.stage(stream, 3_000_000L) as StoreResult.Ok).value
                    check(store.promote(staged) is StoreResult.Ok)
                    database.documentDao().insert(DocumentEntity(UUID.randomUUID().toString(), "GENERAL",
                        "Synthetic performance $index", "application/octet-stream", staged.privateFileId,
                        staged.sizeBytes, staged.sha256Hex, "TINK_STREAMING_AEAD_V1", null, "FILES",
                        null, null, null, clock.now().toEpochMilli(), null))
                }
            }
            val period = Period(clock.today().minusYears(10), clock.today().plusYears(10))
            val totals = LedgerRepository(database).totals(period)
            val balances = LedgerRepository(database).recordedBalances(clock.today())
            val rows = ExportSchema.TABLES.associateWith { table ->
                database.openHelper.readableDatabase.query("SELECT count(*) FROM \"$table\"").use {
                    it.moveToFirst(); it.getLong(0)
                }
            }
            val peakHeap = AtomicLong()
            val peakPss = AtomicLong()
            val running = AtomicBoolean(true)
            fun sample() {
                val runtime = Runtime.getRuntime()
                peakHeap.accumulateAndGet(runtime.totalMemory() - runtime.freeMemory(), ::maxOf)
                peakPss.accumulateAndGet(Debug.getPss().toLong() * 1024, ::maxOf)
            }
            val sampler = Thread({ while (running.get()) { sample(); Thread.sleep(100) } }, "restore-memory-sampler")
            sampler.start()
            try {
                val start = SystemClock.elapsedRealtime()
                var events = 0
                val exported = ExportCoordinator(onProgress = { events++ }).export(
                    { backup.outputStream() }, { backup.inputStream() },
                    DatabaseBackupSource(database, store, JsonValue.obj("example" to JsonValue.Bool(true))),
                    phrase, "performance-test", 2)
                report.put("exportAndVerifyMillis", SystemClock.elapsedRealtime() - start)
                    .put("exportProgressEvents", events).put("backupBytes", backup.length())
                assertEquals(1_500_000_000L, exported.manifest.totalAttachmentBytes)
                assertEquals(500, exported.manifest.totalAttachments())
                val restoreStart = SystemClock.elapsedRealtime()
                val phases = mutableListOf<String>()
                RestorePreparation(context).prepare(backup.inputStream(), phrase, clock.today(),
                    onPhase = { phases += it.name }).use { restored ->
                    assertEquals(rows, restored.manifest.tables.associate { it.name to it.rows })
                    assertEquals(totals, restored.finances.currencies.mapValues { it.value.totals })
                    assertEquals(balances, restored.finances.currencies.mapValues { it.value.recordedBalance })
                    assertEquals(exported.manifest, restored.manifest)
                    report.put("restorePreparationMillis", SystemClock.elapsedRealtime() - restoreStart)
                        .put("restorePhases", phases.joinToString(","))
                }
                sample()
                report.put("peakManagedHeapBytes", peakHeap.get()).put("peakPssBytes", peakPss.get())
                    .put("maxHeapBytes", Runtime.getRuntime().maxMemory()).put("status", "passed")
            } finally { running.set(false); sampler.join() }
        } catch (failure: Throwable) {
            report.put("status", "failed").put("failureType", failure.javaClass.name)
            throw failure
        } finally { save(); backup.delete() }
    }

    private class RandomBytes(private var remaining: Long, seed: Long) : InputStream() {
        private val random = java.util.Random(seed)
        private val block = ByteArray(8192)
        private var position = block.size
        override fun read(): Int {
            if (remaining == 0L) return -1
            if (position == block.size) { random.nextBytes(block); position = 0 }
            remaining--
            return block[position++].toInt() and 255
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return -1
            val count = minOf(length.toLong(), remaining).toInt()
            var copied = 0
            while (copied < count) {
                if (position == block.size) { random.nextBytes(block); position = 0 }
                val size = minOf(count - copied, block.size - position)
                block.copyInto(bytes, offset + copied, position, position + size)
                position += size; copied += size
            }
            remaining -= count
            return count
        }
    }
}
