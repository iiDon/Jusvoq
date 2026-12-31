package app.jusvoq.android

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opens the list of tasks this phone can repeat. Nothing is shown while there is none. */
@Composable
internal fun OwnWaysList() {
    val context = LocalContext.current
    val book = remember(context) { WayBook.of(context) }
    val ways by book.list.collectAsState()
    var open by remember { mutableStateOf(false) }
    // Reading decrypts a file.
    LaunchedEffect(book) { withContext(Dispatchers.IO) { book.load() } }
    if (ways.isEmpty()) return
    val title = tr("Remembered tasks", "الطلبات المحفوظة")
    CardAction({ open = true }) { Text("$title (${ways.size})") }
    if (open) ChoiceDialog(title, { open = false }) {
        val scope = rememberCoroutineScope()
        val english = tr("en", "ar") == "en"
        fun change(block: () -> Unit) { scope.launch(Dispatchers.IO) { block() } }
        ways.forEach { way ->
            Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                // One stop for a screen reader, or "Delete" comes between the sentence and what it is about.
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(way.sentence, fontWeight = FontWeight.Medium)
                    val date = DateFormat.getDateInstance(DateFormat.MEDIUM, if (english) Locale.ENGLISH else Locale.forLanguageTag("ar")).format(Date(way.learned))
                    Note(remember(way.app) { appName(context, way.app) } + " · " + date + if (way.known) "" else tr(" · done once so far", " · مرة وحدة للحين"))
                }
                val delete = tr("Delete “${way.sentence}”", "حذف «${way.sentence}»")
                TextButton({ change { book.remove(way.key) } }, Modifier.heightIn(min = MIN_TARGET).semantics { contentDescription = delete }) {
                    Text(tr("Delete", "حذف"), color = MaterialTheme.colorScheme.error)
                }
            }
        }
        TextButton({ change(book::clear) }, Modifier.heightIn(min = MIN_TARGET)) {
            Text(tr("Delete all", "حذف الكل"), color = MaterialTheme.colorScheme.error)
        }
    }
}

private fun appName(context: Context, app: String) = try {
    context.packageManager.getApplicationInfo(app, 0).loadLabel(context.packageManager).toString()
} catch (_: PackageManager.NameNotFoundException) { app }
