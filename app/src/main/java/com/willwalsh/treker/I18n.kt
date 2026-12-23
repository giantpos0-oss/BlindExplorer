package com.willwalsh.treker

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * BlindExplorer's languages. Every phrase on screen or spoken is written in English in the code and passed
 * through [tr]; the translation comes from assets/i18n/<language>.json, which maps each English phrase
 * (with %1$s, %2$s ... where the code fills things in) to its translation. A phrase with no translation
 * stays in English, so nothing is ever missing.
 *
 * The language follows the phone's, unless one is chosen in Settings and help, under Language. It's settled
 * once when BlindExplorer starts; changing it restarts the app, so everything (enum labels included) is in
 * the new language.
 */
object I18n {
    /** The languages BlindExplorer speaks: code to its own name for itself. */
    val languages = listOf("en" to "English", "es" to "Español", "ar" to "العربية", "ja" to "日本語", "de" to "Deutsch", "tr" to "Türkçe")

    /** The language in use: en, es, ar, ja, de or tr. */
    var lang = "en"
        private set
    val locale: Locale get() = Locale.forLanguageTag(lang)
    private var table: Map<String, String> = emptyMap()

    private const val PREFS = "settings"
    private const val KEY = "app_language"

    /** The chosen language, or "" to follow the phone. */
    fun chosen(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") ?: ""

    fun choose(context: Context, code: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, code).commit()
    }

    fun init(context: Context) {
        val want = chosen(context).ifBlank { Locale.getDefault().language }
        lang = languages.firstOrNull { it.first == want }?.first ?: "en"
        table = if (lang == "en") emptyMap() else load(context, lang)
    }

    private fun load(context: Context, code: String): Map<String, String> = runCatching {
        val json = context.assets.open("i18n/$code.json").bufferedReader().use { it.readText() }
        val o = org.json.JSONObject(json)
        buildMap { for (k in o.keys()) put(k, o.getString(k)) }
    }.getOrDefault(emptyMap())

    /** [base] in the app's language, for Activities and the Application (layout direction, system text). */
    fun wrap(base: Context): Context {
        if (lang == "en" && chosen(base).isBlank()) return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    fun translate(english: String): String = table[english] ?: english

    /** A docs file name in the app's language, like user-guide.es.md; English is the plain name. */
    fun doc(name: String): String = if (lang == "en") "$name.md" else "$name.$lang.md"
}

/** [english] in the app's language. */
fun tr(english: String): String = I18n.translate(english)

/** [english], a format with %1$s, %2$s ..., in the app's language, filled in with [args]. */
fun tr(english: String, vararg args: Any?): String {
    val t = I18n.translate(english)
    return runCatching { String.format(I18n.locale, t, *args) }.getOrElse { String.format(Locale.US, english, *args) }
}
