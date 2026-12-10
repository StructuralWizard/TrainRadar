package com.metranos.trainradar.nativeapp.country

import com.metranos.trainradar.nativeapp.text.WebTexts

/**
 * The picker's texts: the web's (web/js/i18n*.js: country names, "All of
 * Spain", "Areas", "Map"…) and the two it has no text for yet, written here
 * in every language the app has.
 */
class CountryTexts(val web: WebTexts) {
    private val lang = web.lang

    fun t(key: String, vararg vars: Pair<String, Any>) = web.t(key, *vars)

    /** A country's name; one still being built says so (main.js countryName). */
    fun name(code: String, hidden: List<String> = emptyList()): String {
        val n = web.t(Countries.nameKey(code))
        return if (code in hidden) "$n (${web.t("countryTesting")})" else n
    }

    val title: String get() = TITLE[lang] ?: TITLE.getValue("en")
    val list: String get() = LIST[lang] ?: LIST.getValue("en")
    val map: String get() = web.t("tabMap")

    companion object {
        private val TITLE = mapOf(
            "es" to "Elige un país", "en" to "Choose a country", "pt" to "Escolha um país", "ja" to "国を選ぶ", "fr" to "Choisir un pays",
            "de" to "Land wählen", "it" to "Scegli un paese", "nl" to "Kies een land", "da" to "Vælg et land", "sv" to "Välj ett land",
            "nb" to "Velg et land", "fi" to "Valitse maa", "pl" to "Wybierz kraj", "cs" to "Vyberte zemi", "sk" to "Vyberte krajinu",
            "hu" to "Válassz országot", "et" to "Vali riik", "zh" to "选择国家", "zh-TW" to "選擇國家", "zh-HK" to "選擇國家", "tl" to "Pumili ng bansa",
        )
        private val LIST = mapOf(
            "es" to "Lista", "en" to "List", "pt" to "Lista", "ja" to "リスト", "fr" to "Liste", "de" to "Liste", "it" to "Elenco",
            "nl" to "Lijst", "da" to "Liste", "sv" to "Lista", "nb" to "Liste", "fi" to "Luettelo", "pl" to "Lista", "cs" to "Seznam",
            "sk" to "Zoznam", "hu" to "Lista", "et" to "Nimekiri", "zh" to "列表", "zh-TW" to "列表", "zh-HK" to "列表", "tl" to "Listahan",
        )

        /** The languages the app has (i18n.js LOCALES). */
        val LANGS: Set<String> get() = WebTexts.LOCALES.keys
        internal val titles get() = TITLE
        internal val lists get() = LIST
    }
}
