package app.daftar.di

import app.daftar.data.db.DatabaseState
import app.daftar.domain.time.AppClock
import app.daftar.domain.time.SystemAppClock
import app.daftar.root.AppDataController
import app.daftar.root.AttachmentGraph
import app.daftar.root.LedgerGraph
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object LedgerModule {

    @Provides
    @Singleton
    fun appClock(): AppClock = SystemAppClock

    @Provides
    @Singleton
    fun ledgerGraph(data: AppDataController, clock: AppClock, attachments: AttachmentGraph,
        ocrFallback: app.daftar.data.ocr.OcrSpaceFallback): LedgerGraph =
        LedgerGraph(
            database = {
                (data.state.value as? DatabaseState.Ready)?.database
                    ?: error("financial screens are composed only after the database is Ready")
            },
            clock = clock,
            attachmentService = { db -> attachments.importService(db) },
            privateStore = { db -> attachments.privateFileStore(db) },
            remoteAmountFallback = ocrFallback::recognizeAmount,
            remoteDateFallback = ocrFallback::recognizeDate,
            remoteFallbackEnabled = ocrFallback::isEnabled,
        )
}
