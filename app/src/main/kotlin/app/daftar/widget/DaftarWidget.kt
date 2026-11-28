package app.daftar.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.daftar.MainActivity
import app.daftar.R
import app.daftar.domain.metrics.DashboardHorizon
import app.daftar.navigation.ExpenseShortcutActivity
import app.daftar.root.LedgerGraph
import app.daftar.ui.formatMoney
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DaftarWidgetEntryPoint { fun ledgerGraph(): LedgerGraph }

/** Home-screen widget: balance and the nearest due item. Tap opens the app (behind its lock); "+" opens quick add. */
class DaftarWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try { DaftarWidget.refresh(context) } finally { pending.finish() }
        }
    }
}

object DaftarWidget {
    private const val PREFS = "daftar_widget"
    private val dateFormat = DateTimeFormatter.ofPattern("d/M", Locale.ENGLISH)

    /** Recomputes from the database when it is open; otherwise keeps showing the last values. */
    suspend fun refresh(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        runCatching {
            val graph = EntryPointAccessors.fromApplication(app, DaftarWidgetEntryPoint::class.java).ledgerGraph()
            val snapshot = graph.dashboard.observe(DashboardHorizon.MONTH_END).first()
            val balance = formatMoney(snapshot.balance(snapshot.defaultCurrency))
            val next = snapshot.metrics.nearest.firstOrNull()
            val nearest = next?.let { "${it.title} · ${formatMoney(it.amount)} · ${it.dueDate.format(dateFormat)}" }.orEmpty()
            prefs.edit().putString("balance", balance).putString("nearest", nearest).apply()
        }
        render(app, prefs.getString("balance", null), prefs.getString("nearest", null))
    }

    private fun render(app: Context, balance: String?, nearest: String?) {
        val views = RemoteViews(app.packageName, R.layout.widget_daftar)
        views.setTextViewText(R.id.widget_balance, balance ?: app.getString(R.string.widget_open_app))
        views.setTextViewText(R.id.widget_nearest, if (balance == null) "" else nearest?.ifEmpty { null } ?: app.getString(R.string.widget_none))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }, flags)
        val add = PendingIntent.getActivity(app, 1, Intent(app, ExpenseShortcutActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }, flags)
        views.setOnClickPendingIntent(R.id.widget_root, open)
        views.setOnClickPendingIntent(R.id.widget_add, add)
        val manager = AppWidgetManager.getInstance(app)
        val ids = manager.getAppWidgetIds(ComponentName(app, DaftarWidgetProvider::class.java))
        if (ids.isNotEmpty()) manager.updateAppWidget(ids, views)
    }
}
