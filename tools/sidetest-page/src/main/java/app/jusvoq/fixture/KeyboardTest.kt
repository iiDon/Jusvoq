package app.jusvoq.fixture

import android.app.Activity
import android.os.Bundle
import android.view.WindowInsets
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** An inert editor and a stable marker that stays visible above the keyboard. */
class KeyboardTest : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val editor = EditText(this).apply {
            hint = "Fixture editor"
            isSingleLine = true
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 180, 32, 0)
            addView(TextView(context).apply { text = "Keyboard fixture marker" })
            addView(editor)
        })
        editor.requestFocus()
        editor.post { editor.windowInsetsController?.show(WindowInsets.Type.ime()) }
    }
}
