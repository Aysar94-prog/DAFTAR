package app.daftar.data

import app.daftar.domain.DomainModule

/**
 * Marker for the Android data module (Room/SQLCipher, files, Keystore arrive in M01-P03 and later).
 */
object DataModule {
    const val NAME = "core:data"
    val dependsOn: String = DomainModule.NAME
}
