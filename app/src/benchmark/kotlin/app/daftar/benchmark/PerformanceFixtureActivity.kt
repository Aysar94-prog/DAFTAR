package app.daftar.benchmark

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import app.daftar.data.attachment.ImportOutcome
import app.daftar.data.attachment.ImportSource
import app.daftar.data.ops.NewMovement
import app.daftar.data.security.PinVerifier
import app.daftar.data.security.SecureResult
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.lock.AppLockController
import app.daftar.root.AppDataController
import app.daftar.root.LedgerGraph
import dagger.hilt.android.AndroidEntryPoint
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Dedicated synthetic data; no helper is packaged in debug/release, no production data is erased. */
@AndroidEntryPoint
class PerformanceFixtureActivity : ComponentActivity() {
    @Inject lateinit var controller: AppDataController
    @Inject lateinit var graph: LedgerGraph
    @Inject lateinit var verifier: PinVerifier
    @Inject lateinit var lock: AppLockController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = TextView(this).apply { text = "BENCHMARK_FIXTURE_PREPARING" }
        setContentView(status)
        lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { prepare() } }
            status.text = if (result.isSuccess) "BENCHMARK_FIXTURE_READY" else "BENCHMARK_FIXTURE_FAILED"
            if (result.isFailure) {
                android.util.Log.e("DaftarBenchmarkFixture", "Synthetic fixture failed", result.exceptionOrNull())
                writeProof(JSONObject().put("ready", false)
                    .put("errorType", result.exceptionOrNull()!!.javaClass.simpleName))
            }
        }
    }

    private suspend fun prepare() {
        check(packageName.endsWith(".benchmark"))
        verifyMinifiedOcr()
        controller.prepareUnlock()
        val db = graph.db
        val movements = db.movementDao().count()
        val documents = db.documentDao().count()
        if (movements == 10_000 && documents == 500 && verifier.isEnrolled()) {
            val links = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM movement_document").use { it.moveToFirst(); it.getInt(0) }
            check(links == 500)
            writeProof(JSONObject().put("ready", true).put("synthetic", true).put("movements", movements).put("documents", documents).put("links", links))
            return
        }
        check(movements == 0 && documents == 0) { "Refuse to overwrite an unexpected fixture" }
        check(verifier.enroll("482916".toCharArray()) is SecureResult.Success)
        lock.onPinEnrolled()
        graph.ops.enableCurrency(Currency.JOD, true)
        val linkedMovements = mutableListOf<String>()
        db.withTransaction {
            repeat(10_000) { index ->
                val classification = if (index % 3 == 0) Classification.INCOME else Classification.EXPENSE
                val category = if (classification == Classification.INCOME) "sys.income.salary" else "sys.expense.food"
                val result = graph.ops.recordMovement("BENCHMARK:MOVEMENT:$index", NewMovement(
                    classification.direction, classification, category, Money(1000L + index, Currency.JOD),
                    graph.clock.today().minusDays((index % 365).toLong()), note = "بيانات أداء اصطناعية $index",
                ))
                check(result is Outcome.Ok)
                if (index < 500) linkedMovements += result.value.value
            }
        }
        val imports = requireNotNull(graph.attachments())
        repeat(500) { index ->
            val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.rgb(index % 256, index / 256, 17))
            val bytes = ByteArrayOutputStream().use { out -> image.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
            image.recycle()
            val staged = imports.stage({ bytes.inputStream() }, bytes.size.toLong(), "image/png", "RECEIPT", ImportSource.DOCUMENT_PICKER)
            check(staged is ImportOutcome.Staged)
            val document = requireNotNull(imports.commit(staged.staged.jobId, "مستند أداء اصطناعي $index"))
            check(graph.ops.attachDocument("BENCHMARK:ATTACH:$index", linkedMovements[index], document) is Outcome.Ok)
        }
        check(db.movementDao().count() == 10_000 && db.documentDao().count() == 500)
        writeProof(JSONObject().put("ready", true).put("synthetic", true).put("movements", 10_000).put("documents", 500).put("links", 500))
    }

    private fun writeProof(value: JSONObject) {
        if (value.optBoolean("ready")) value.put("ocrSmokePassed", true)
        File(requireNotNull(getExternalFilesDir(null)), "benchmark-fixture.json").writeText(value.toString(), Charsets.UTF_8)
    }

    private suspend fun verifyMinifiedOcr() {
        val bitmap = Bitmap.createBitmap(900, 220, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            canvas.drawText("12345", 40f, 150f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 120f
                typeface = android.graphics.Typeface.MONOSPACE
            })
            val lines = app.daftar.data.ocr.OcrEngine.recognize(bitmap)
            check(lines.any { it.text.contains("12345") }) { "Minified OCR failed synthetic text" }
        } finally { bitmap.recycle() }
    }
}
