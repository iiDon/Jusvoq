package app.jusvoq.android

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Where the time of the last voice requests went. It shows numbers only and opens the list. */
@Composable
internal fun SpeedRow() {
    val list by RequestTimes.shared.list.collectAsState()
    var open by remember { mutableStateOf(false) }
    val title = tr("Speed of the last request", "سرعة آخر طلب")
    val english = tr("en", "ar") == "en"
    Surface({ open = true }, Modifier.fillMaxWidth().semantics { role = Role.Button }, shape = RoundedCornerShape(24.dp),
        color = colors.surface, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.heightIn(min = 56.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Note(list.firstOrNull()?.let { RequestTimesText.summary(it, english) }?.ifEmpty { null }
                ?: tr("No voice request yet", "ما فيه طلب صوتي للحين"))
        }
    }
    if (open) ChoiceDialog(title, { open = false }) { SpeedList(list, english) }
}

@Composable
private fun SpeedList(list: List<RequestNumbers>, english: Boolean) {
    val context = LocalContext.current
    var copied by remember(list) { mutableStateOf(false) }
    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Note(tr("Times and token counts only, never your words. Kept until the app closes, for the last ${RequestTimes.KEPT} requests with a chat model. Never sent.",
            "أوقات وعدد الرموز فقط، بدون كلامك. تبقى لين يتقفل التطبيق، لآخر ${RequestTimes.KEPT} طلب مع نماذج الدردشة، وما تُرسل لأحد."))
        if (list.isEmpty()) Text(tr("No voice request yet", "ما فيه طلب صوتي للحين"))
        else CardAction({
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Jusvoq", RequestTimesText.all(list, english)))
            copied = true
        }) { Text(if (copied) tr("Copied", "تم النسخ") else tr("Copy", "نسخ")) }
        list.forEachIndexed { index, numbers ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(RequestTimesText.title(index, numbers, english), fontWeight = FontWeight.SemiBold)
                RequestTimesText.summary(numbers, english).takeIf { it.isNotEmpty() }?.let { Text(it) }
                RequestTimesText.details(numbers, english).forEach { Note(it) }
            }
        }
    }
}
