package me.mauri.books

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** English / Spanish (the app is bilingual): "auto" follows the device's language. */
object Lang {
    /** Compose state: every screen reading [t] recomposes when it changes. */
    var choice by mutableStateOf("auto")
        private set
    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) { prefs = ctx.getSharedPreferences("lang", Context.MODE_PRIVATE); choice = prefs?.getString("lang", "auto") ?: "auto" }
    fun set(v: String) { prefs?.edit()?.putString("lang", v)?.apply(); choice = v }

    val es get() = when (choice) { "es" -> true; "en" -> false; else -> Locale.getDefault().language == "es" }
}

/** The text in the app's language. */
fun t(en: String, es: String) = if (Lang.es) es else en

/** Settings → Language. */
@Composable
fun LanguagePicker() = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(t("Language", "Idioma"), fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Color.White)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("auto" to t("Automatic", "Automático"), "en" to "English", "es" to "Español").forEach { (v, label) ->
            FilterChip(selected = Lang.choice == v, onClick = { Lang.set(v) }, label = { Text(label) }, border = chipRing(Lang.choice == v))
        }
    }
}
