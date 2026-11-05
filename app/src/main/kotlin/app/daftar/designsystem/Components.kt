package app.daftar.designsystem

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Financial status shown by [StatusChip]. Each status has a visual marker and a spoken label. */
enum class FinancialStatus { MoneyIn, MoneyOut, Upcoming, Review, Assumed }

/** The default 32dp-wide handle is interactive; give it the required 48dp touch width. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccessibleSheetDragHandle(modifier: Modifier = Modifier) {
    BottomSheetDefaults.DragHandle(modifier = modifier, width = 48.dp)
}

@Composable
fun statusColor(status: FinancialStatus): Color {
    val c = DaftarThemeTokens.financial
    return when (status) {
        FinancialStatus.MoneyIn -> c.moneyIn
        FinancialStatus.MoneyOut -> c.moneyOut
        FinancialStatus.Upcoming -> c.upcoming
        FinancialStatus.Review -> c.review
        FinancialStatus.Assumed -> c.assumed
    }
}

/**
 * Status chip: a coloured dot plus text, so meaning never depends on colour alone (05 §7).
 * "Upcoming" and "Assumed" use an outlined (dashed-equivalent) style to separate expected
 * from actual money (05 §1.4).
 */
@Composable
fun StatusChip(status: FinancialStatus, label: String, modifier: Modifier = Modifier) {
    val color = statusColor(status)
    val expected = status == FinancialStatus.Upcoming || status == FinancialStatus.Assumed
    Surface(
        modifier = modifier.semantics { contentDescription = label },
        shape = RoundedCornerShape(50),
        color = if (expected) Color.Transparent else color.copy(alpha = 0.12f),
        border = if (expected) BorderStroke(1.dp, color) else null,
    ) {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Text(label, style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

/** Standard content card with an optional heading announced as a heading to screen readers. */
@Composable
fun DaftarCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    outlined: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            }
            content()
        }
    }
    if (outlined) {
        OutlinedCard(modifier = modifier.fillMaxWidth(), content = body)
    } else {
        Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(), content = body)
    }
}

/** Primary action pinned to the bottom for one-handed use; touch target ≥ 56dp (05 §1.3). */
@Composable
fun PrimaryBottomButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .heightIn(min = 56.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Empty state: explains the next step and offers the action that performs it (05 §7). */
@Composable
fun EmptyState(message: String, actionText: String?, onAction: (() -> Unit)?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (actionText != null && onAction != null) {
            Button(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(actionText) }
        }
    }
}

/**
 * Loading skeleton used instead of spinners or temporary zeros, which could be misread as real
 * amounts (05 §7).
 */
@Composable
fun LoadingSkeleton(loadingLabel: String, modifier: Modifier = Modifier, lines: Int = 3) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "skeletonAlpha",
    )
    Column(
        modifier = modifier.fillMaxWidth().semantics { contentDescription = loadingLabel },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        repeat(lines) { index ->
            Box(
                Modifier
                    .fillMaxWidth(if (index == lines - 1) 0.6f else 1f)
                    .height(18.dp)
                    .alpha(alpha)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f), RoundedCornerShape(6.dp)),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}
