package app.daftar.navigation

import app.daftar.designsystem.AccessibleSheetDragHandle

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import app.daftar.R
import app.daftar.data.db.DatabaseState
import app.daftar.designsystem.EmptyState
import app.daftar.designsystem.LoadingSkeleton
import app.daftar.domain.movement.Direction
import app.daftar.feature.categories.CategoriesScreen
import app.daftar.feature.checks.*
import app.daftar.feature.debts.DebtDetailScreen
import app.daftar.feature.debts.DebtFormScreen
import app.daftar.feature.debts.DebtsScreen
import app.daftar.feature.dashboard.DashboardScreen
import app.daftar.feature.obligations.ObligationDetailScreen
import app.daftar.feature.obligations.ObligationFormScreen
import app.daftar.feature.upcoming.ObligationArchiveScreen
import app.daftar.feature.upcoming.UpcomingScreen
import app.daftar.feature.onboarding.CurrencySetupScreen
import app.daftar.feature.settings.CurrencySettingsScreen
import app.daftar.feature.settings.NotificationPermissionViewModel
import app.daftar.feature.settings.ReminderSettingsScreen
import app.daftar.feature.settings.rememberNotificationEnabler
import app.daftar.feature.reports.ReportsScreen
import app.daftar.feature.documents.*
import app.daftar.feature.settings.ChangePinScreen
import app.daftar.feature.settings.SecuritySettingsScreen
import app.daftar.feature.settings.SettingsScreen
import app.daftar.feature.settings.SchedulesSettingsScreen
import app.daftar.feature.transactions.DeletedMovementsScreen
import app.daftar.feature.transactions.FormEvent
import app.daftar.feature.transactions.MovementDetailScreen
import app.daftar.feature.transactions.MovementFormScreen
import app.daftar.feature.transactions.TransactionsScreen
import app.daftar.lock.LockGate
import app.daftar.lock.LockState
import app.daftar.root.LedgerGraph
import app.daftar.root.RecoveryScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Root composable: the lock gate decides whether anything financial may be composed at all.
 * While not [LockState.Unlocked], only lock screens exist in the composition — no tab, no
 * financial ViewModel (M01-P02-T02). After unlock: database open, then currency setup, then the app.
 */
@Composable
fun DaftarRoot(
    lockState: LockState,
    databaseState: DatabaseState,
    onCancelLock: () -> Unit,
    onRetryDatabase: () -> Unit,
    onExit: () -> Unit,
    duePending: Boolean = false,
) {
    var restoringRecovery by rememberSaveable { mutableStateOf(false) }
    when (lockState) {
        LockState.NeedsEnrollment, LockState.Locked ->
            LockGate(lockState = lockState, viewModel = hiltViewModel(), onCancel = onCancelLock)
        LockState.Unlocked -> when (databaseState) {
            DatabaseState.Opening -> Loading()
            is DatabaseState.Ready -> Column {
                RestoreCompletionNotice()
                if (duePending) Text(stringResource(R.string.check_processing_pending), modifier = Modifier.fillMaxWidth().padding(12.dp).testTag("due_checks_pending"))
                SetupGate(onExit)
            }
            DatabaseState.KeyUnavailable, DatabaseState.Corrupt, DatabaseState.MigrationFailed -> if(restoringRecovery)
                app.daftar.feature.backup.RestoreScreen(hiltViewModel(key="recovery-restore"),{restoringRecovery=false})
                else RecoveryScreen(databaseState, onRetryDatabase,{restoringRecovery=true})
        }
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
        LoadingSkeleton(loadingLabel = stringResource(R.string.loading_data))
    }
}

@Composable
private fun RestoreCompletionNotice() {
    val context=androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        val complete=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val commit=app.daftar.data.backup.RestoreFileCommit.forContext(context)
            if(commit.completed){commit.acknowledgeCompletion();true}else false
        }
        if(complete) android.widget.Toast.makeText(context,R.string.restore_success,android.widget.Toast.LENGTH_LONG).show()
    }
}

/** True once a default currency exists (SCR-04 done); null while loading. */
@HiltViewModel
class SetupStatusViewModel @Inject constructor(graph: LedgerGraph) : ViewModel() {
    val ready: StateFlow<Boolean?> = graph.db.currencyDao().observeAll().map { list -> list.any { it.isDefault } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

/** First run cannot reach Home without a default currency (M02-P03-T01 acceptance). */
@Composable
private fun SetupGate(onExit: () -> Unit) {
    val status: SetupStatusViewModel = hiltViewModel()
    val ready by status.ready.collectAsStateWithLifecycle()
    var newBook by rememberSaveable { mutableStateOf(false) }
    var restoring by rememberSaveable { mutableStateOf(false) }
    when (ready) {
        null -> Loading()
        false -> when {
            restoring -> app.daftar.feature.backup.RestoreScreen(hiltViewModel(key="first-restore"),{restoring=false})
            newBook -> CurrencySetupScreen(hiltViewModel())
            else -> Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                androidx.compose.material3.Button(onClick={newBook=true},modifier=Modifier.testTag("onboarding_new")){Text(stringResource(R.string.restore_start_fresh))}
                androidx.compose.material3.Button(onClick={restoring=true},modifier=Modifier.testTag("onboarding_restore")){Text(stringResource(R.string.restore_title))}
            }
        }
        true -> DaftarApp(onExit = onExit)
    }
}

/** Undo for a just-saved entry (SCR-07): reverses it with a fresh operation key. */
@HiltViewModel
class UndoViewModel @Inject constructor(private val graph: LedgerGraph) : ViewModel() {
    fun undo(movementId: String) {
        viewModelScope.launch {
            val current = graph.db.movementDao().find(movementId) ?: return@launch
            if (!current.reversed) graph.ops.reverseMovement("UI:${UUID.randomUUID()}", movementId, current.version)
        }
    }
}

private val RouteListSaver: Saver<List<Route>, List<String>> = Saver(
    save = { routes ->
        routes.map {
            when (it) {
                is Route.DocumentDetail -> "document:${it.documentId}"
                is Route.DocumentImport -> "document_import:${it.instance}"
                is Route.Tab -> "tab:${it.tab.name}"
                is Route.AddMovement -> "add:${it.direction.name}:${it.instance}"
                is Route.EditMovement -> "edit:${it.movementId}"
                is Route.MovementDetail -> "detail:${it.movementId}"
                Route.Reports -> "reports"
                is Route.ReportReview -> "report_review:${it.start}:${it.end}:${it.currency}"
                Route.CheckReview -> "check_review"
                Route.DeletedMovements -> "deleted"
                Route.Export -> "export"
                Route.Restore -> "restore"
                Route.Settings -> "settings"
                Route.Schedules -> "schedules"
                Route.Security -> "security"
                Route.ChangePin -> "change_pin"
                Route.Currencies -> "currencies"
                Route.Categories -> "categories"
                Route.AddObligation -> "add_obligation"
                is Route.ObligationDetail -> "obligation:${it.obligationId}"
                Route.ObligationArchive -> "obligation_archive"
                Route.ReminderSettings -> "reminder_settings"
                Route.AddDebt -> "add_debt"
                is Route.DebtDetail -> "debt:${it.debtId}"
                is Route.Checks -> "checks:${it.drafts}"
                is Route.CheckForm -> "check_form:${it.checkId.orEmpty()}:${it.instance}"
                is Route.CheckDetail -> "check_detail:${it.checkId}"
                is Route.CheckLink -> "check_link:${it.debtId.orEmpty()}:${it.checkId.orEmpty()}:${it.instance}"
            }
        }
    },
    restore = { saved ->
        saved.mapNotNull { s ->
            val (kind, arg) = s.substringBefore(':') to s.substringAfter(':', "")
            when (kind) {
                "document" -> Route.DocumentDetail(arg)
                "document_import" -> Route.DocumentImport(arg)
                "tab" -> runCatching { Route.Tab(TopLevelDestination.valueOf(arg)) }.getOrNull()
                "add" -> runCatching { Route.AddMovement(Direction.valueOf(arg.substringBefore(':')),
                    arg.substringAfter(':', "").ifEmpty { java.util.UUID.randomUUID().toString() }) }.getOrNull()
                "edit" -> Route.EditMovement(arg)
                "detail" -> Route.MovementDetail(arg)
                "deleted" -> Route.DeletedMovements
                "export" -> Route.Export
                "restore" -> Route.Restore
                "settings" -> Route.Settings
                "schedules" -> Route.Schedules
                "security" -> Route.Security
                "change_pin" -> Route.ChangePin
                "currencies" -> Route.Currencies
                "categories" -> Route.Categories
                "add_obligation" -> Route.AddObligation
                // The payment sheet is not reopened after process death; the details screen is.
                "obligation" -> Route.ObligationDetail(arg)
                "obligation_archive" -> Route.ObligationArchive
                "reminder_settings" -> Route.ReminderSettings
                "add_debt" -> Route.AddDebt
                "debt" -> Route.DebtDetail(arg)
                "reports" -> Route.Reports
                "report_review" -> arg.split(':').let {p->if(p.size==3)Route.ReportReview(p[0],p[1],p[2])else null}
                "check_review" -> Route.CheckReview
                "checks" -> Route.Checks(arg.toBoolean())
                "check_form" -> arg.split(':').let { parts -> if (parts.size == 2) Route.CheckForm(parts[0].ifEmpty { null }, parts[1]) else null }
                "check_detail" -> Route.CheckDetail(arg)
                "check_link" -> arg.split(':').let { parts -> if (parts.size == 3) Route.CheckLink(parts[0].ifEmpty { null }, parts[1].ifEmpty { null }, parts[2]) else null }
                else -> null
            }
        }
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DaftarApp(onExit: () -> Unit) {
    var saved by rememberSaveable(stateSaver = RouteListSaver) { mutableStateOf(listOf<Route>(Route.Tab(TopLevelDestination.HOME))) }
    val stack = remember { AppBackStack(saved) }
    var entries by remember { mutableStateOf(stack.entries) }
    var quickAdd by rememberSaveable { mutableStateOf(false) }
    var quickAddPosition by rememberSaveable { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var scaffoldHeight by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var permissionSheet by rememberSaveable { mutableStateOf(false) }
    val permission: NotificationPermissionViewModel = hiltViewModel()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val undo: UndoViewModel = hiltViewModel()
    val savedMessage = stringResource(R.string.saved_message)
    val undoLabel = stringResource(R.string.action_undo)

    fun sync() {
        entries = stack.entries
        saved = stack.entries
    }
    fun go(route: Route) {
        stack.push(route); sync()
    }
    fun back() {
        if (stack.back()) sync() else onExit()
    }
    fun onSaved(event: FormEvent.Saved) {
        back()
        if (event.undoable) scope.launch {
            val r = snackbar.showSnackbar(savedMessage, actionLabel = undoLabel, withDismissAction = true, duration = SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) undo.undo(event.movementId)
        }
    }

    /**
     * A new bill or series is shown where it lives: the Upcoming tab. The first time an obligation
     * with reminders is saved without notification permission, SCR-42 explains and asks.
     */
    fun onObligationSaved(withReminders: Boolean) {
        stack.select(TopLevelDestination.UPCOMING); sync()
        if (withReminders && !permission.canPost() && !permission.prefs.value.rationaleShown) permissionSheet = true
        else scope.launch { snackbar.showSnackbar(savedMessage, withDismissAction = true, duration = SnackbarDuration.Short) }
    }

    val external: app.daftar.AppViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    var expenseShortcutFocus by rememberSaveable { mutableStateOf(0) }
    val pending by external.pendingDestination.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(pending) {
        val checkId = external.pendingCheckId
        when (external.consumePendingDestination()) {
            PendingDestination.ADD_EXPENSE -> {
                stack.openExpenseShortcut(); sync()
                expenseShortcutFocus++
            }
            PendingDestination.CHECK_DETAIL -> if (checkId != null) go(Route.CheckDetail(checkId))
            null -> Unit
        }
    }
    val onTab = entries.last() is Route.Tab
    val currentTab = stack.currentTab
    Scaffold(
        modifier = Modifier.onSizeChanged { scaffoldHeight = it.height },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (onTab) NavigationBar {
                TopLevelDestination.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { stack.select(tab); sync() },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(stringResource(tab.labelRes)) },
                        modifier = Modifier.testTag("tab_${tab.name}"),
                    )
                }
            }
        },
        floatingActionButton = {
            if (onTab && currentTab != TopLevelDestination.DOCUMENTS) {
                app.daftar.designsystem.MovableQuickAddButton(scaffoldHeight, quickAddPosition, { quickAddPosition = it }, { quickAdd = true })
            }
        },
    ) { padding ->
        NavDisplay(
            backStack = entries,
            modifier = Modifier.padding(padding),
            onBack = { back() },
            entryProvider = { route ->
                NavEntry(route) {
                    when (route) {
                        is Route.Tab -> when (route.tab) {
                            TopLevelDestination.HOME -> DashboardScreen(
                                hiltViewModel(),
                                onExport = { go(Route.Export) },
                                onSettings = { go(Route.Settings) },
                                onReports = { go(Route.Reports) },
                                onReview = { go(Route.CheckReview) },
                                onUpcoming = { stack.select(TopLevelDestination.UPCOMING); sync() },
                                onDebts = { stack.select(TopLevelDestination.DEBTS); sync() },
                                onTransactions = { stack.select(TopLevelDestination.TRANSACTIONS); sync() },
                                onChecks = { go(Route.Checks(true)) },
                                onExpected = { item ->
                                    go(when (item.kind) {
                                        app.daftar.domain.metrics.ExpectedKind.CHECK -> Route.CheckDetail(item.id)
                                        app.daftar.domain.metrics.ExpectedKind.INCOME -> Route.Schedules
                                        app.daftar.domain.metrics.ExpectedKind.DEBT -> Route.DebtDetail(item.id)
                                        else -> Route.ObligationDetail(item.id)
                                    })
                                },
                                onMovement = { go(Route.MovementDetail(it)) },
                                onNewExpense = { go(Route.AddMovement(Direction.OUT)) },
                                onNewCheck = { go(Route.CheckForm()) },
                                onNewBill = { go(Route.AddObligation) },
                            )
                            TopLevelDestination.TRANSACTIONS -> TransactionsScreen(
                                hiltViewModel(), onOpen = { go(Route.MovementDetail(it)) }, onOpenDeleted = { go(Route.DeletedMovements) },
                                onOpenObligation = { go(Route.ObligationDetail(it)) }, onOpenCheck = { go(Route.CheckDetail(it)) }, onOpenDebt = { go(Route.DebtDetail(it)) }, onIncome = { go(Route.Schedules) },
                                onEdit = { go(Route.EditMovement(it)) },
                            )
                            TopLevelDestination.UPCOMING -> UpcomingScreen(
                                hiltViewModel(), permission, onOpen = { go(Route.ObligationDetail(it)) },
                                onPay = { go(Route.ObligationDetail(it, pay = true)) }, onArchive = { go(Route.ObligationArchive) },
                                onCheck = { go(Route.CheckDetail(it)) }, onDebt = { go(Route.DebtDetail(it)) }, onDrafts = { go(Route.Checks(true)) }, onIncome = { go(Route.Schedules) },
                            )
                            TopLevelDestination.DEBTS -> DebtsScreen(hiltViewModel(), onOpen = { go(Route.DebtDetail(it)) })
                            TopLevelDestination.DOCUMENTS -> DocumentsScreen(hiltViewModel(),onOpen={go(Route.DocumentDetail(it))},onImport={go(Route.DocumentImport())})
                        }
                        is Route.DocumentImport -> DocumentImportScreen(hiltViewModel(key="document-import-${route.instance}"),onDone={stack.replaceTop(Route.DocumentDetail(it));sync()},onBack=::back)
                        is Route.DocumentDetail -> DocumentDetailScreen(hiltViewModel(key="document-${route.documentId}"),route.documentId,::back,onTarget={type,id->
                            go(when(type){"MOVEMENT"->Route.MovementDetail(id);"OBLIGATION"->Route.ObligationDetail(id);"DEBT"->Route.DebtDetail(id);else->Route.CheckDetail(id)})
                        })
                        is Route.AddMovement -> MovementFormScreen(
                            hiltViewModel(key = "add-${route.instance}"), route.direction, null, ::onSaved, onClose = ::back,
                            focusRequest = if (route.direction == Direction.OUT) expenseShortcutFocus else 0,
                        )
                        is Route.EditMovement -> MovementFormScreen(
                            hiltViewModel(key = "edit-${route.movementId}"), Direction.OUT, route.movementId, { back() }, onClose = ::back,
                        )
                        is Route.MovementDetail -> MovementDetailScreen(
                            hiltViewModel(key = "detail-${route.movementId}"), route.movementId,
                            onEdit = { go(Route.EditMovement(it)) }, onBack = ::back, onDocument={go(Route.DocumentDetail(it))}, onCheck={go(Route.CheckDetail(it))},
                        )
                        Route.DeletedMovements -> DeletedMovementsScreen(hiltViewModel(), onBack = ::back)
                        Route.Export -> app.daftar.feature.backup.ExportScreen(hiltViewModel(), onBack = ::back)
                        Route.Restore -> app.daftar.feature.backup.RestoreScreen(hiltViewModel(),onBack=::back,onExport={go(Route.Export)})
                        Route.Settings -> SettingsScreen(onBack = ::back, onCurrencies = { go(Route.Currencies) }, onCategories = { go(Route.Categories) },
                            onReminders = { go(Route.ReminderSettings) }, onSecurity = { go(Route.Security) }, onSchedules = { go(Route.Schedules) },
                            onExport = { go(Route.Export) }, onRestore = {go(Route.Restore)})
                        Route.Schedules -> SchedulesSettingsScreen(hiltViewModel(), onBack = ::back, onAddBill = { go(Route.AddObligation) },
                            onOpenObligation = { go(Route.ObligationDetail(it)) })
                        Route.ReminderSettings -> ReminderSettingsScreen(hiltViewModel(), permission, onBack = ::back)
                        Route.Security -> SecuritySettingsScreen(hiltViewModel(), onBack = ::back, onChangePin = { go(Route.ChangePin) })
                        Route.ChangePin -> {
                            val changed = stringResource(R.string.security_pin_changed)
                            ChangePinScreen(hiltViewModel(key = "change-pin"),
                                onDone = { back(); scope.launch { snackbar.showSnackbar(changed, withDismissAction = true, duration = SnackbarDuration.Short) } },
                                onBack = ::back)
                        }
                        // After saving, the new debt's details replace the form.
                        Route.AddDebt -> DebtFormScreen(hiltViewModel(key = "add-debt"), onSaved = { stack.replaceTop(Route.DebtDetail(it)); sync() },
                            onClose = ::back)
                        is Route.DebtDetail -> DebtDetailScreen(hiltViewModel(key = "debt-${route.debtId}"), route.debtId,
                            onOpenMovement = { go(Route.MovementDetail(it)) }, onBack = ::back, onDocument={go(Route.DocumentDetail(it))},
                            onOpenCheck = { go(Route.CheckDetail(it)) }, onLinkCheck = { go(Route.CheckLink(debtId = route.debtId)) }, applyFromCheck = route.apply)
                        Route.Reports -> ReportsScreen(hiltViewModel(),onBack=::back,
                            onReview={p,c->go(Route.ReportReview(p.start.toString(),p.endInclusive.toString(),c))},
                            onExpected={item->go(when(item.kind){app.daftar.domain.metrics.ExpectedKind.CHECK->Route.CheckDetail(item.id);app.daftar.domain.metrics.ExpectedKind.INCOME->Route.Schedules;app.daftar.domain.metrics.ExpectedKind.DEBT->Route.DebtDetail(item.id);else->Route.ObligationDetail(item.id)})},
                            onDebt={go(Route.DebtDetail(it))},onRepair={go(Route.CheckForm(it))})
                        is Route.ReportReview -> CheckReviewScreen(hiltViewModel(key="report-review-${route.start}-${route.end}-${route.currency}"),
                            onCheck={go(Route.CheckDetail(it))},onRepair={go(Route.CheckForm(it))},onDebt={go(Route.DebtDetail(it,true))},onMovement={go(Route.MovementDetail(it))},onBack=::back,
                            period=app.daftar.domain.metrics.Period(java.time.LocalDate.parse(route.start),java.time.LocalDate.parse(route.end)),currency=app.daftar.domain.money.Currency.fromCode(route.currency))
                        Route.CheckReview -> CheckReviewScreen(hiltViewModel(), onCheck = { go(Route.CheckDetail(it)) },
                            onRepair = { go(Route.CheckForm(it)) }, onDebt = { go(Route.DebtDetail(it, true)) }, onMovement = { go(Route.MovementDetail(it)) }, onBack = ::back)
                        is Route.Checks -> ChecksScreen(hiltViewModel(), route.drafts,
                            onOpen = { go(if (it.status == "DRAFT") Route.CheckForm(it.id) else Route.CheckDetail(it.id)) }, onAdd = { go(Route.CheckForm()) }, onBack = ::back)
                        is Route.CheckForm -> CheckFormScreen(hiltViewModel(key = "check-form-${route.instance}"), route.checkId,
                            onSaved = { result -> stack.replaceTop(if (result.active) Route.CheckDetail(result.id) else Route.Checks(true)); sync() },
                            onExisting = { go(Route.CheckDetail(it)) }, onClose = ::back)
                        is Route.CheckDetail -> CheckDetailScreen(hiltViewModel(key = "check-${route.checkId}"), route.checkId,
                            onBack = ::back, onLink = { go(Route.CheckLink(checkId = route.checkId)) },
                            onDebt = { id, apply -> go(Route.DebtDetail(id, apply)) }, onMovement = { go(Route.MovementDetail(it)) },
                            onAddDebt = { go(Route.AddDebt) }, onReplace = { go(Route.CheckForm()) }, onRepair = { go(Route.CheckForm(route.checkId)) },onDocument={go(Route.DocumentDetail(it))})
                        is Route.CheckLink -> DebtCheckLinkSheet(hiltViewModel(key = "check-link-${route.instance}"), route.debtId, route.checkId, ::back)
                        Route.Currencies -> CurrencySettingsScreen(hiltViewModel(), onBack = ::back)
                        Route.Categories -> CategoriesScreen(hiltViewModel(), onBack = ::back)
                        Route.AddObligation -> ObligationFormScreen(hiltViewModel(key = "add-obligation"),
                            onSaved = { onObligationSaved(it.withReminders) }, onClose = ::back)
                        is Route.ObligationDetail -> ObligationDetailScreen(
                            hiltViewModel(key = "obligation-${route.obligationId}"), route.obligationId, route.pay,
                            onOpenMovement = { go(Route.MovementDetail(it)) }, onBack = ::back, onDocument={go(Route.DocumentDetail(it))},
                        )
                        Route.ObligationArchive -> ObligationArchiveScreen(hiltViewModel(), onOpen = { go(Route.ObligationDetail(it)) }, onBack = ::back)
                    }
                }
            },
        )
    }

    if (permissionSheet) {
        ModalBottomSheet(dragHandle = { AccessibleSheetDragHandle() }, onDismissRequest = { permissionSheet = false; permission.markRationaleShown() }) {
            NotificationRationale(permission, onDone = { permissionSheet = false })
        }
    }

    if (quickAdd) {
        ModalBottomSheet(dragHandle = { AccessibleSheetDragHandle() }, onDismissRequest = { quickAdd = false }) {
            QuickAddSheet(
                onPick = { direction -> quickAdd = false; go(Route.AddMovement(direction)) },
                onBill = { quickAdd = false; go(Route.AddObligation) },
                onDebt = { quickAdd = false; go(Route.AddDebt) },
                onCheck = { quickAdd = false; go(Route.CheckForm()) },
                onDocument = {quickAdd=false;go(Route.DocumentImport())},
            )
        }
    }
}

/** SCR-42: why reminders need the notification permission; "Later" leaves the in-app badge in place. */
@Composable
private fun NotificationRationale(permission: NotificationPermissionViewModel, onDone: () -> Unit) {
    val enable = rememberNotificationEnabler(permission) { onDone() }
    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("notification_rationale"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.permission_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.permission_body))
        OutlinedButton(onClick = enable, modifier = Modifier.fillMaxWidth().testTag("permission_allow")) {
            Text(stringResource(R.string.permission_allow))
        }
        TextButton(onClick = { permission.markRationaleShown(); onDone() }, modifier = Modifier.testTag("permission_later")) {
            Text(stringResource(R.string.permission_later))
        }
    }
}

/** SCR-41: expense, income and bills/installments now; checks, debts and documents arrive with their milestones. */
@Composable
private fun QuickAddSheet(onPick: (Direction) -> Unit, onBill: () -> Unit, onDebt: () -> Unit, onCheck: () -> Unit, onDocument: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onPick(Direction.OUT) }, modifier = Modifier.weight(1f).testTag("quick_expense")) {
                Text(stringResource(R.string.class_expense))
            }
            OutlinedButton(onClick = { onPick(Direction.IN) }, modifier = Modifier.weight(1f).testTag("quick_income")) {
                Text(stringResource(R.string.class_income))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onBill, modifier = Modifier.weight(1f).testTag("quick_bill")) {
                Text(stringResource(R.string.quick_bill))
            }
            OutlinedButton(onClick = onDebt, modifier = Modifier.weight(1f).testTag("quick_debt")) {
                Text(stringResource(R.string.quick_debt))
            }
        }
        OutlinedButton(onClick = onCheck, modifier = Modifier.fillMaxWidth().testTag("quick_check")) { Text(stringResource(R.string.check_manual)) }
        OutlinedButton(onClick=onDocument,modifier=Modifier.fillMaxWidth().testTag("quick_document")){Text(stringResource(R.string.doc_import))}
    }
}

@Composable
private fun TabPlaceholder(tab: TopLevelDestination) {
    Box(Modifier.fillMaxSize().testTag("screen_${tab.name}"), contentAlignment = Alignment.Center) {
        EmptyState(message = stringResource(R.string.tab_placeholder, stringResource(tab.labelRes)), actionText = null, onAction = null)
    }
}
