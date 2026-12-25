package app.schemaline.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.schemaline.BuildConfig
import app.schemaline.LocalApp
import app.schemaline.R
import app.schemaline.data.Settings
import app.schemaline.data.Theme
import app.schemaline.ui.ChoiceRow
import app.schemaline.ui.Heading
import app.schemaline.ui.ItemRow
import app.schemaline.ui.Page
import app.schemaline.ui.Scrolling
import app.schemaline.ui.Sheet
import app.schemaline.ui.Small
import app.schemaline.ui.SwitchRow
import app.schemaline.ui.coloured
import app.schemaline.ui.t

@Composable
fun SettingsPage() {
    val app = LocalApp.current
    val saved by app.store.saved.collectAsState()
    val settings = saved.settings
    fun change(new: Settings) = app.store.change { copy(settings = new) }
    var licences by remember { mutableStateOf(false) }
    Page(t(R.string.settings)) { bars ->
        Scrolling(Modifier.padding(bars)) {
            ChoiceRow(t(R.string.theme), settings.theme, listOf(Theme.SYSTEM to t(R.string.theme_system), Theme.LIGHT to t(R.string.theme_light), Theme.DARK to t(R.string.theme_dark))) { change(settings.copy(theme = it)) }
            Heading(t(R.string.writing_sql))
            ChoiceRow(t(R.string.text_size), settings.size, listOf(11, 12, 13, 14, 16, 18, 21, 24).map { it to "$it" }) { change(settings.copy(size = it)) }
            SwitchRow(t(R.string.wrap_lines), settings.wrap) { change(settings.copy(wrap = it)) }
            Text(coloured("SELECT TOP (10) name, price * 1.19 AS gross -- with tax\nFROM shop.part WHERE price > 20;"), Modifier.padding(16.dp, 8.dp), fontFamily = FontFamily.Monospace, fontSize = androidx.compose.ui.unit.TextUnit(settings.size.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp), softWrap = settings.wrap)
            Heading(t(R.string.about))
            ItemRow(t(R.string.app_name), t(R.string.version_is, BuildConfig.VERSION_NAME))
            ItemRow(t(R.string.licences), t(R.string.licences_hint)) { licences = true }
        }
    }
    if (licences) Sheet({ licences = false }, t(R.string.licences)) {
        Small(t(R.string.licences_text), Modifier.padding(16.dp, 4.dp))
        SelectionContainer(Modifier.padding(16.dp, 8.dp)) { Text(remember { app.context.assets.open("lucide-LICENSE.txt").use { it.readBytes().decodeToString() } }, style = MaterialTheme.typography.bodySmall) }
    }
}
