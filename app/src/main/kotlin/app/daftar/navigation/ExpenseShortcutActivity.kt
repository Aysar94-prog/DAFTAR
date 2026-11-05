package app.daftar.navigation

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.daftar.MainActivity

/** Static shortcuts clear their target task; this no-UI task preserves the existing locked app/draft. */
class ExpenseShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Do not forward any incoming extras, URI, flags, component or ClipData.
        startActivity(Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(PendingDestination.EXTRA_DESTINATION, PendingDestination.ADD_EXPENSE.intentValue)
        })
        finish()
    }
}
