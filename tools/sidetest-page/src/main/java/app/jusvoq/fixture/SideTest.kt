package app.jusvoq.fixture
import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.*
class SideTest : ComponentActivity() {
    private var resized by mutableStateOf(false)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !intent.getBooleanExtra("split", false)) return
        intent.removeExtra("split")
        startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
        ))
    }

    override fun onResume() {
        super.onResume()
        // Same device clock as debug dispatch. Submission precedes physical display.
        val view = window.decorView
        view.viewTreeObserver.registerFrameCommitCallback {
            android.util.Log.d("JusvoqLaunch", "commit ${android.os.SystemClock.elapsedRealtimeNanos()}")
        }
        view.invalidate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        resized = intent.getBooleanExtra("resize", false)
    }

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent {
        var picked by remember { mutableStateOf("-") }
        // Optional: lets a short or large-font screen reach both rows. The room below them lets any row move up.
        val page = Modifier.fillMaxSize().background(Color.White)
        val scrolls = intent.getBooleanExtra("scroll", false)
        Column((if (scrolls) page.verticalScroll(rememberScrollState()).padding(bottom = 480.dp) else page).padding(top = 120.dp)) {
            Text("Picked: $picked", fontSize = 20.sp)
            Row {
                for (label in listOf("Send", "Delete")) {
                    // The original tap point remains inside the enlarged button.
                    val extra = if (resized && label == "Delete") 24.dp else 0.dp
                    Text(label, Modifier.clickable { picked = label }.padding(end = extra).padding(20.dp), fontSize = 22.sp)
                }
            }
            @Composable fun row(title: String, names: List<String>) { Text(title, fontSize = 22.sp, modifier = Modifier.padding(16.dp).fillMaxWidth())
                LazyRow { items(names) { n -> Box(Modifier.padding(8.dp).size(130.dp, 110.dp).background(Color(0xFFDDE6FF)).clickable { picked = n }) { Text(n, Modifier.padding(12.dp), fontSize = 18.sp) } } } }
            row("Stores", listOf("Zara","Nike","Adidas","Puma","Gap","Mango","Guess","Levis","Aldo","Fossil","Swatch","Lego"))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                row("المطاعم", listOf("البيك","هرفي","كودو","ماكدونالدز","شاورمر","مايسترو","دومينوز","برجر كنج","صب واي","الطازج","جان برجر","كنتاكي")) }
        } } }
}
