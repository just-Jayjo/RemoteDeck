package app.remotedeck

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * App language. English by default (owner's choice for the public version); 繁體中文 can be picked in Settings.
 * Every piece of UI text is written as tr("中文", "English"); the screen redraws when the language changes.
 */
object Lang {
    var zh by mutableStateOf(false)
    fun load(ctx: Context) { zh = ctx.getSharedPreferences("remotedeck", Context.MODE_PRIVATE).getString("lang", "en") == "zh" }
    fun set(ctx: Context, chinese: Boolean) {
        zh = chinese
        ctx.getSharedPreferences("remotedeck", Context.MODE_PRIVATE).edit().putString("lang", if (chinese) "zh" else "en").apply()
    }
}

fun tr(zh: String, en: String): String = if (Lang.zh) zh else en
