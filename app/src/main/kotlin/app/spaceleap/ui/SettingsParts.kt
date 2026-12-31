package app.spaceleap.ui

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

// What every settings page is built from.

internal val quiet @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** A group of rows on one card. `note` explains them underneath. */
@Composable internal fun Section(title: String? = null, note: String? = null, content: @Composable ColumnScope.() -> Unit) = Column {
    if (title != null) Text(title, Modifier.padding(start = 20.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = quiet)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainer), content = content)
    if (note != null) Note(note, Modifier.padding(20.dp, 10.dp, 20.dp, 0.dp))
}

@Composable internal fun Note(text: String, modifier: Modifier = Modifier, isProblem: Boolean = false) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = if (isProblem) MaterialTheme.colorScheme.error else quiet)

@Composable internal fun Line() = HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)

/** A title, something about it, and whatever belongs at the end. */
@Composable internal fun Item(title: String, detail: String? = null, modifier: Modifier = Modifier, isProblem: Boolean = false, end: @Composable () -> Unit = {}) =
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).padding(20.dp, 12.dp, 16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Note(detail, isProblem = isProblem)
        }
        end()
    }

@Composable internal fun Done() = Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.primary, CircleShape).semantics { contentDescription = "Done" }, contentAlignment = Alignment.Center) {
    Icon(Icons.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
}

@Composable internal fun Toggle(title: String, detail: String?, isOn: Boolean, isEnabled: Boolean = true, isProblem: Boolean = false, set: (Boolean) -> Unit) =
    Item(title, detail, Modifier.toggleable(isOn, enabled = isEnabled, role = Role.Switch, onValueChange = set), isProblem) { Switch(isOn, null, enabled = isEnabled) }

/** Shows the choice made, and all of them once it is tapped. `detail` says more about one. */
@Composable internal fun <T> Choices(title: String, all: List<T>, chosen: T?, name: (T) -> String, detail: (T) -> String? = { null }, choose: (T) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    // Long choices go under the title, where there is room for them.
    val value = chosen?.let(name) ?: "Choose"
    val isWide = title.length + value.length > 30
    Item(title, value.takeIf { isWide }, Modifier.clickable { isOpen = !isOpen }) { if (!isWide) Text(value, color = quiet, style = MaterialTheme.typography.bodyLarge) }
    AnimatedVisibility(isOpen) {
        Column(Modifier.padding(bottom = 8.dp)) {
            for (choice in all) Row(Modifier.fillMaxWidth().selectable(choice == chosen, role = Role.RadioButton) { choose(choice); isOpen = false }.heightIn(min = 48.dp).padding(20.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(name(choice), style = MaterialTheme.typography.bodyLarge, fontWeight = if (choice == chosen) FontWeight.SemiBold else FontWeight.Normal)
                    detail(choice)?.let { Note(it) }
                }
                if (choice == chosen) Icon(Icons.Check, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable internal fun Entry(title: String, value: String, isLong: Boolean = false, isSecret: Boolean = false, hint: String? = null, keyboard: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    var text by remember { mutableStateOf(value) }
    OutlinedTextField(text, { text = it; onChange(it) }, Modifier.fillMaxWidth().padding(16.dp, if (isLong) 16.dp else 6.dp), label = { Text(title) }, placeholder = hint?.let { { Text(it) } },
        singleLine = !isLong, minLines = if (isLong) 3 else 1, shape = RoundedCornerShape(16.dp), visualTransformation = if (isSecret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (isSecret) KeyboardType.Password else keyboard, autoCorrectEnabled = isLong))
}

/** Keeps the clock and the phone's other symbols readable: light over the character's sky, and as usual elsewhere. */
@Composable internal fun StatusSymbols(isOverSky: Boolean) {
    val view = LocalView.current
    val isLight = isOverSky || isSystemInDarkTheme()
    SideEffect { (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view).isAppearanceLightStatusBars = !isLight } }
}

/** How far the sky reaches, nearly. */
internal val skyHeight = 220.dp

/** A round button with only a symbol, such as the way back. */
@Composable internal fun SymbolButton(name: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) =
    Box(modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = name }, contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(24.dp), tint = tint) }
