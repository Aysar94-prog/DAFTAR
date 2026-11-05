package app.daftar.test

import androidx.compose.ui.test.*

/** Existing financial flows explicitly choose a fresh book after PIN enrollment (SCR03/44). */
fun chooseNewBook(nodes:SemanticsNodeInteractionsProvider,waitUntil:(Long,()->Boolean)->Unit) {
    waitUntil(30_000) {
        nodes.onAllNodes(hasTestTag("onboarding_new") or hasTestTag("screen_currency_setup")).fetchSemanticsNodes().isNotEmpty()
    }
    if(nodes.onAllNodes(hasTestTag("onboarding_new")).fetchSemanticsNodes().isNotEmpty())
        nodes.onNodeWithTag("onboarding_new").performClick()
}
