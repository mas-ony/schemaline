package app.schemaline.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.schemaline.LocalNav
import app.schemaline.R

@Composable fun t(@StringRes id: Int, vararg args: Any) = stringResource(id, *args)
@Composable fun count(id: Int, number: Number) = pluralStringResource(id, number.toInt(), plain(number.toLong()))

/** A number with the thousands apart, as this phone's language writes it. */
fun plain(number: Long): String = java.text.NumberFormat.getIntegerInstance().format(number)

// Pages

/** The bars around a page. [main] pages have no back arrow. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String, subtitle: String? = null, main: Boolean = false, onTitle: (() -> Unit)? = null, onBack: () -> Unit = LocalNav.current::back, actions: @Composable RowScope.() -> Unit = {},
    button: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column(if (onTitle == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onTitle)) {
                        Text(title, Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        if (subtitle != null) Small(subtitle, maxLines = 1)
                    }
                },
                navigationIcon = { if (!main) IconAction(R.drawable.ic_arrow_left, t(R.string.back), onClick = onBack) },
                actions = actions,
            )
        },
        floatingActionButton = button,
        contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime),
        content = content,
    )
}

@Composable
fun Scrolling(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(vertical = 8.dp), content = content)
}

/** What a page says when it has nothing to show. */
@Composable
fun Empty(@DrawableRes icon: Int, title: String, text: String = "", modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit = {}) =
    Column(modifier.fillMaxWidth().padding(32.dp, 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Icon(painterResource(icon), null, Modifier.size(40.dp), MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (text.isNotEmpty()) Text(text, Modifier.widthIn(max = 360.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        actions()
    }

@Composable
fun Waiting(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { CircularProgressIndicator() }

// Parts

@Composable
fun Small(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines: Int = Int.MAX_VALUE) =
    Text(text, modifier, color, maxLines = maxLines, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(16.dp, 20.dp, 16.dp, 6.dp).semantics { heading() }, MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)

@Composable
fun IconAction(@DrawableRes icon: Int, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = LocalContentColor.current, onClick: () -> Unit) =
    IconButton(onClick, modifier, enabled) { Icon(painterResource(icon), label, Modifier.size(22.dp), if (enabled) color else LocalContentColor.current) }

/** One row of a list. */
@Composable
fun ItemRow(
    label: String, hint: String? = null, @DrawableRes icon: Int? = null, modifier: Modifier = Modifier, color: Color = Color.Unspecified,
    leading: (@Composable () -> Unit)? = icon?.let { { Icon(painterResource(it), null, Modifier.size(20.dp), if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else color) } },
    trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null,
) = ListItem(
    modifier = if (onClick == null) modifier else modifier.clickable(role = Role.Button, onClick = onClick),
    leadingContent = leading, trailingContent = trailing, supportingContent = hint?.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
) { Text(label, color = color) }

@Composable
fun SwitchRow(label: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) =
    ItemRow(label, hint, modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange), trailing = { Switch(checked, null) })

/** A setting with a few values: the row shows the current one and opens a list of all. */
@Composable
fun <T> ChoiceRow(label: String, value: T, options: List<Pair<T, String>>, onChange: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ItemRow(label, options.find { it.first == value }?.second, onClick = { open = true })
    if (open) Choose(label, options, value, { open = false }, onChange)
}

/** A question with a few answers. */
@Composable
fun <T> Choose(title: String, options: List<Pair<T, String>>, value: T? = null, onClose: () -> Unit, onChoose: (T) -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(title) },
    text = {
        Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
            for ((option, name) in options) Row(
                Modifier.fillMaxWidth().selectable(option == value, role = Role.RadioButton) {
                    onClose()
                    onChoose(option)
                }.padding(vertical = 12.dp),
                Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
            ) {
                RadioButton(option == value, null)
                Text(name, style = MaterialTheme.typography.bodyLarge)
            }
        }
    },
    confirmButton = { TextButton(onClose) { Text(t(R.string.cancel)) } },
)

/** An entry of a menu. A [checked] one is a switch. */
class Entry(val label: String, @DrawableRes val icon: Int? = null, val enabled: Boolean = true, val checked: Boolean? = null, val action: () -> Unit)

/** The three dots. */
@Composable
fun Menu(vararg entries: Entry?) = Box {
    var open by remember { mutableStateOf(false) }
    IconAction(R.drawable.ic_ellipsis_vertical, t(R.string.more)) { open = true }
    DropdownMenu(open, { open = false }) {
        for (entry in entries.filterNotNull()) DropdownMenuItem(
            { Text(entry.label) },
            {
                open = false
                entry.action()
            },
            if (entry.checked == null) Modifier else Modifier.toggleable(entry.checked, role = Role.Checkbox) {
                open = false
                entry.action()
            },
            leadingIcon = (if (entry.checked == true) R.drawable.ic_check else entry.icon).let { icon -> { if (icon == null) Spacer(Modifier.size(20.dp)) else Icon(painterResource(icon), null, Modifier.size(20.dp)) } },
            enabled = entry.enabled,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, title: String? = null, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(onClose, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            if (title != null) Text(title, Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }

/** Asks before something that cannot be undone. */
@Composable
fun Confirm(title: String, confirm: String, text: String, onClose: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = {
        TextButton({
            onClose()
            onConfirm()
        }) { Text(confirm, color = MaterialTheme.colorScheme.error) }
    },
    dismissButton = { TextButton(onClose) { Text(t(R.string.cancel)) } },
)

/** Asks for a short text. The old one is marked, so that typing replaces it. */
@Composable
fun Prompt(title: String, value: String, confirm: String, onClose: () -> Unit, onDone: (String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(0, value.length))) }
    val focus = remember { FocusRequester() }
    val text = field.text.trim()
    val done = {
        onClose()
        onDone(text)
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            OutlinedTextField(field, { field = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions { if (text.isNotEmpty()) done() })
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        confirmButton = { TextButton(done, enabled = text.isNotEmpty()) { Text(confirm) } },
        dismissButton = { TextButton(onClose) { Text(t(R.string.cancel)) } },
    )
}

/** A field of a form. */
@Composable
fun Field(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String? = null, wrong: String? = null, keyboard: KeyboardType = KeyboardType.Uri,
    last: Boolean = false, trailing: (@Composable () -> Unit)? = null, hidden: Boolean = false, onDone: () -> Unit = {},
) = OutlinedTextField(
    value, onChange, modifier.fillMaxWidth().padding(16.dp, 4.dp), label = { Text(label) }, singleLine = true, isError = wrong != null,
    supportingText = (wrong ?: hint)?.let { { Text(it) } }, trailingIcon = trailing,
    visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard, imeAction = if (last) ImeAction.Done else ImeAction.Next),
    keyboardActions = KeyboardActions(onDone = { onDone() }),
)

/** A field for a password, which can be shown. */
@Composable
fun Password(label: String, value: String, onChange: (String) -> Unit, hint: String? = null, last: Boolean = false, onDone: () -> Unit = {}) {
    var shown by remember { mutableStateOf(false) }
    Field(
        label, value, onChange, hint = hint, keyboard = KeyboardType.Password, last = last, hidden = !shown, onDone = onDone,
        trailing = { IconAction(if (shown) R.drawable.ic_eye_off else R.drawable.ic_eye, t(if (shown) R.string.hide_password else R.string.show_password)) { shown = !shown } },
    )
}
