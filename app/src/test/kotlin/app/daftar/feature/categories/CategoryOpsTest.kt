package app.daftar.feature.categories

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.data.ops.CategoryError
import app.daftar.data.ops.CategoryResult
import app.daftar.data.ops.NewMovement
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.CategoryKind
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.feature.TestAppClock
import app.daftar.feature.inMemoryLedger
import app.daftar.root.LedgerGraph
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M02-P03-T04: TC-CAT-01 and TC-CAT-02 on a real (in-memory) schema with triggers. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class CategoryOpsTest {

    private lateinit var graph: LedgerGraph
    private lateinit var db: AppDatabase
    private val clock = TestAppClock()

    @Before
    fun setUp() = runBlocking {
        val (g, d) = inMemoryLedger(clock)
        graph = g; db = d
        graph.ops.enableCurrency(Currency.JOD, makeDefault = true)
    }

    @After fun tearDown() = db.close()

    private suspend fun spend(categoryId: String, minor: Long) =
        graph.ops.recordMovement("k-${System.nanoTime()}", NewMovement(Direction.OUT, Classification.EXPENSE, categoryId,
            Money(minor, Currency.JOD), clock.today))

    // TC-CAT-01: a category with history cannot be deleted; archive hides it but history keeps it.
    @Test
    fun usedCategoryCannotBeDeletedButCanBeArchived() = runBlocking {
        val id = (graph.categories.create(CategoryKind.EXPENSE, "مقهى", "cup", "#000000") as CategoryResult.Ok).id
        spend(id, 2_000)
        assertEquals(CategoryResult.Refused(CategoryError.IN_USE), graph.categories.deleteIfUnused(id))
        assertEquals(CategoryResult.Ok(id), graph.categories.archive(id))
        assertTrue(db.categoryDao().active("EXPENSE").none { it.id == id })
        assertEquals(id, db.movementDao().all().single().categoryId) // history keeps its category
        // A new entry cannot use the archived category.
        assertTrue(spend(id, 1_000) is app.daftar.domain.Outcome.Err)
    }

    @Test
    fun unusedCategoryIsDeletedAndOtherIsProtected() = runBlocking {
        val id = (graph.categories.create(CategoryKind.INCOME, "إيجار محل", "store", "#111111") as CategoryResult.Ok).id
        assertEquals(CategoryResult.Ok(id), graph.categories.deleteIfUnused(id))
        assertNull(db.categoryDao().find(id))
        assertEquals(CategoryResult.Refused(CategoryError.PROTECTED), graph.categories.deleteIfUnused("sys.expense.other"))
        assertEquals(CategoryResult.Refused(CategoryError.PROTECTED), graph.categories.archive("sys.income.other"))
        assertEquals(CategoryResult.Refused(CategoryError.NAME_REQUIRED), graph.categories.create(CategoryKind.EXPENSE, "  ", "x", "#000"))
    }

    // TC-CAT-02: merging moves every movement in one audited operation; totals do not change.
    @Test
    fun mergeMovesHistoryAndKeepsTotals() = runBlocking {
        val source = (graph.categories.create(CategoryKind.EXPENSE, "بنزين", "fuel", "#000") as CategoryResult.Ok).id
        spend(source, 5_000); spend(source, 7_000); spend("sys.expense.food", 1_000)
        val before = graph.ledger.totals(app.daftar.domain.metrics.Period(clock.today, clock.today))
        assertEquals(CategoryResult.Ok("sys.expense.fuel"), graph.categories.merge(source, "sys.expense.fuel"))
        val moved = db.movementDao().all().filter { it.categoryId == "sys.expense.fuel" }
        assertEquals(2, moved.size)
        assertTrue(moved.all { it.version == 2 })
        assertNotNull(db.categoryDao().find(source)!!.archivedAt)
        assertEquals("sys.expense.fuel", db.categoryDao().find(source)!!.mergedIntoId)
        assertEquals(before, graph.ledger.totals(app.daftar.domain.metrics.Period(clock.today, clock.today)))
        assertEquals(CategoryResult.Refused(CategoryError.KIND_MISMATCH), graph.categories.merge("sys.expense.food", "sys.income.salary"))
        assertEquals(CategoryResult.Refused(CategoryError.PROTECTED), graph.categories.unarchive(source))
    }

    @Test
    fun renameChangesLabelOnly() = runBlocking {
        assertEquals(CategoryResult.Ok("sys.expense.food"), graph.categories.update("sys.expense.food", "مطاعم", "food", "#B3261E"))
        assertEquals("مطاعم", db.categoryDao().find("sys.expense.food")!!.customName)
    }
}
