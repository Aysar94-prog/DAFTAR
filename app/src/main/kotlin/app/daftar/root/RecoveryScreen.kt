package app.daftar.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.daftar.R
import app.daftar.data.db.DatabaseState
import app.daftar.designsystem.PrimaryBottomButton

/**
 * SCR-40 (simplified, M01-P03-T01): shown when the encrypted data cannot be opened. It explains
 * the situation and offers retry. It never deletes data; "start fresh" and restore-from-export
 * entry points arrive with M06-P02 / M05-P04.
 */
@Composable
fun RecoveryScreen(state: DatabaseState, onRetry: () -> Unit, onRestore: () -> Unit = {}) {
    val body = when (state) {
        DatabaseState.KeyUnavailable -> R.string.recovery_key_body
        DatabaseState.MigrationFailed -> R.string.recovery_migration_body
        else -> R.string.recovery_corrupt_body
    }
    Surface(Modifier.fillMaxSize().testTag("screen_recovery")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.weight(1f).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    stringResource(if (state == DatabaseState.MigrationFailed) R.string.recovery_migration_title else R.string.recovery_title),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(stringResource(body), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.recovery_nothing_deleted), style = MaterialTheme.typography.bodyMedium)
                androidx.compose.material3.TextButton(onClick=onRestore,modifier=Modifier.testTag("recovery_restore")) {
                    Text(stringResource(R.string.restore_title))
                }
            }
            PrimaryBottomButton(text = stringResource(R.string.recovery_retry), onClick = onRetry)
        }
    }
}
