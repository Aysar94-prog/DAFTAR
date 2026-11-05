package app.daftar.di

import android.content.Context
import androidx.work.WorkManager
import app.daftar.data.db.AppDatabase
import app.daftar.domain.time.AppClock
import app.daftar.root.AppDataController
import app.daftar.work.ReminderCoordinator
import app.daftar.work.ReminderNotifier
import app.daftar.work.ReminderScheduler
import app.daftar.work.ReminderSettings
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import app.daftar.work.ReminderPrefs

@Module
@InstallIn(SingletonComponent::class)
object WorkModule {
    @Provides @Singleton
    fun dueCheckScheduler(@ApplicationContext context: Context): app.daftar.work.DueCheckScheduler =
        app.daftar.work.DueCheckScheduler { WorkManager.getInstance(context) }
    @Provides @Singleton
    fun assumedPaymentNotifier(@ApplicationContext context: Context, reminders: ReminderNotifier): app.daftar.work.AssumedPaymentNotifier =
        app.daftar.work.AssumedPaymentNotifier(context, reminders)
    @Provides @Singleton
    fun dueCheckCoordinator(@ApplicationContext context: Context, data: AppDataController, clock: AppClock,
        notifier: app.daftar.work.AssumedPaymentNotifier, scheduler: app.daftar.work.DueCheckScheduler): app.daftar.work.DueCheckCoordinator =
        app.daftar.work.DueCheckCoordinator(data, { context.getDatabasePath(AppDatabase.FILE_NAME).exists() }, clock, notifier, scheduler)


    @Provides
    @Singleton
    fun reminderSettings(@ApplicationContext context: Context): ReminderSettings = ReminderSettings(context)

    /** Latest reminder preferences, readable synchronously by the notifier. */
    @Provides
    @Singleton
    fun reminderPrefs(settings: ReminderSettings): StateFlow<ReminderPrefs> =
        settings.prefs.stateIn(CoroutineScope(SupervisorJob()), SharingStarted.Eagerly, ReminderPrefs())

    @Provides
    @Singleton
    fun reminderNotifier(@ApplicationContext context: Context, prefs: StateFlow<ReminderPrefs>): ReminderNotifier =
        ReminderNotifier(context) { prefs.value.hideAmounts }

    @Provides
    @Singleton
    fun reminderScheduler(@ApplicationContext context: Context): ReminderScheduler = ReminderScheduler { WorkManager.getInstance(context) }

    @Provides
    @Singleton
    fun reminderCoordinator(
        @ApplicationContext context: Context,
        data: AppDataController,
        clock: AppClock,
        settings: ReminderSettings,
        notifier: ReminderNotifier,
        scheduler: ReminderScheduler,
    ): ReminderCoordinator = ReminderCoordinator(
        data, { context.getDatabasePath(AppDatabase.FILE_NAME).exists() }, clock, settings, notifier, scheduler,
    )

    @Provides @Singleton
    fun scheduledIncomeScheduler(@ApplicationContext context: Context, clock: AppClock): app.daftar.work.ScheduledIncomeScheduler =
        app.daftar.work.ScheduledIncomeScheduler({ WorkManager.getInstance(context) }, clock)

    @Provides @Singleton
    fun scheduledIncomeCoordinator(@ApplicationContext context: Context, data: AppDataController, clock: AppClock,
        scheduler: app.daftar.work.ScheduledIncomeScheduler): app.daftar.work.ScheduledIncomeCoordinator =
        app.daftar.work.ScheduledIncomeCoordinator(data, { context.getDatabasePath(AppDatabase.FILE_NAME).exists() }, clock, scheduler)
}
