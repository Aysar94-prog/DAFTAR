package app.daftar.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.daftar.R
import kotlin.math.roundToInt

/** The root owns the saved position so opening a detail page does not reset it. */
@Composable
fun MovableQuickAddButton(heightPx: Int, position: Float, onPosition: (Float) -> Unit, onClick: () -> Unit) {
    val clearance = with(LocalDensity.current) { 220.dp.toPx() }
    val travel = (heightPx - clearance).coerceAtLeast(0f)
    var dragging by remember { mutableStateOf(false) }
    var dragPosition by remember { mutableFloatStateOf(position) }
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val opacity by animateFloatAsState(if (dragging || pressed) 0.95f else 0.30f, label = "quickAddOpacity")
    val up = stringResource(R.string.quick_add_move_up)
    val down = stringResource(R.string.quick_add_move_down)
    FloatingActionButton(
        onClick = onClick,
        interactionSource = interactions,
        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = opacity),
        contentColor = MaterialTheme.colorScheme.primary,
        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 0.dp, pressedElevation = 1.dp),
        modifier = Modifier
            .offset { IntOffset(0, -(position.coerceIn(0f, 1f) * travel).roundToInt()) }
            .draggable(rememberDraggableState { delta ->
                if (travel > 0f) {
                    dragPosition = (dragPosition - delta / travel).coerceIn(0f, 1f)
                    onPosition(dragPosition)
                }
            }, Orientation.Vertical, onDragStarted = { dragPosition = position; dragging = true }, onDragStopped = { dragging = false })
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(up) { onPosition((position + 0.15f).coerceAtMost(1f)); true },
                    CustomAccessibilityAction(down) { onPosition((position - 0.15f).coerceAtLeast(0f)); true },
                )
            }.testTag("fab_quick_add"),
    ) {
        Icon(painterResource(android.R.drawable.ic_input_add), contentDescription = stringResource(R.string.quick_add_move_hint))
    }
}
