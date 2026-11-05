package app.daftar.di

import android.content.Context
import app.daftar.root.AppDataController
import app.daftar.root.AttachmentGraph
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DatabaseOpener
import app.daftar.data.db.DbKeyProvider
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureDirs
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    fun dbKeyProvider(@ApplicationContext context: Context, keystore: KeystoreWrapper, dirs: SecureDirs): DbKeyProvider =
        DbKeyProvider(keystore, dirs.dbPassphraseFile(), context.getDatabasePath(AppDatabase.FILE_NAME))

    @Provides
    @Singleton
    fun databaseOpener(@ApplicationContext context: Context, keyProvider: DbKeyProvider,
        restore: app.daftar.feature.backup.RestoreStartupGate): DatabaseOpener =
        DatabaseOpener(context, keyProvider, restore::recover)

    @Provides
    @Singleton
    fun attachmentGraph(@ApplicationContext context: Context, keystore: KeystoreWrapper, dirs: SecureDirs): AttachmentGraph =
        AttachmentGraph(context, keystore, dirs)

    @Provides
    @Singleton
    fun appDataController(opener: DatabaseOpener, attachments: AttachmentGraph, clock: app.daftar.domain.time.AppClock): AppDataController =
        AppDataController(opener, attachments, Dispatchers.IO, clock)
}
