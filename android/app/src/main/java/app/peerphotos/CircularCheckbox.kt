package app.peerphotos

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp

/** The containing tile, settings row, or day button owns the interaction. */
@Composable internal fun CircularCheckbox(checked: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.semantics { toggleableState = if (checked) ToggleableState.On else ToggleableState.Off }.size(24.dp).background(if (checked) colors.primary else colors.surface, CircleShape)
        .border(2.dp, if (checked) colors.primary else colors.outline, CircleShape), contentAlignment = Alignment.Center) {
        if (checked) Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = colors.onPrimary)
    }
}
