package com.metranos.trainradar.nativeapp.more

import com.metranos.trainradar.nativeapp.text.WebTexts

/** The pages of the More sheet: its rows, the language list, settings and backup, About. */
enum class MorePage { MAIN, LANGS, SETTINGS, ABOUT }

/** What a row does when tapped. */
enum class MoreAction { PRO, TRIPS, REPLAY, ALERTS, WIDGET, LANGUAGE, SETTINGS, DOWNLOADS, LEFTY, TRAIN_SIZE, ABOUT, FEEDBACK }

/**
 * One of More's rows (web renderMore's `row()`): [tag] is the web's id, so
 * tests and TalkBack find the same rows in both apps; [on] makes it a switch.
 */
data class MoreRow(
    val action: MoreAction,
    val tag: String,
    val label: String,
    val value: String = "",
    val sub: String? = null,
    val on: Boolean? = null,
    /** Opens the browser (a link, not a page of More). */
    val external: Boolean = false,
)

/** What the sheet shows. */
data class MoreUi(
    val settings: MoreSettings,
    /** Pro is on; null when there is no Pro entry yet (step N5 fills [MorePro]). */
    val pro: Boolean?,
    /** The country shown (web/js/country.js code). */
    val country: String,
    /** The live trains on the map now, for the header; null: not known. */
    val liveTrains: Int?,
    /** Spain's feeds from the central server (live bucket), not the pass-through. */
    val liveBucket: Boolean,
    /** The site (https, ending in "/"), for the legal pages; "" when unknown. */
    val site: String,
    val version: String,
    /** The last result of an export, import or the like (web settingsMsg). */
    val message: String? = null,
    /** Delay alerts (Pro) are on; null where they can't be offered (no live bucket to read). */
    val alerts: Boolean? = null,
    /** The widget row is open: how to add one. */
    val widgetInfo: Boolean = false,
    /** Travellers' reports are on (consent given); null where they aren't offered (outside the UK, no backend). */
    val reports: Boolean? = null,
    /** The replay can be opened here (Spain, with the recorder's files). */
    val replay: Boolean = false,
)

object MoreModel {
    /** web/js/config.js issuesUrl. */
    const val ISSUES_URL = "https://github.com/StructuralWizard/TrainRadar/issues/new/choose"
    const val SOURCE_URL = "https://github.com/StructuralWizard/TrainRadar"

    /** web/js/ui.js OFFICIAL_LINKS: Spain's operators' and Adif's pages. */
    val OFFICIAL_LINKS = listOf(
        "linkAdif" to "https://www.adif.es/viajeros/estado-de-la-red",
        "linkRenfe" to "https://tiempo-real.renfe.com/",
        "linkRenfeLd" to "https://tiempo-real.largorecorrido.renfe.com/",
        "linkOuigo" to "https://www.ouigo.com/es/",
        "linkIryo" to "https://iryo.eu/es",
        "linkAdifMap" to "https://www.adif.es/sobre-adif/red-ferroviaria/mapa",
    )

    /** web/js/ui.js aboutPanel's legal pages, on the site. */
    val LEGAL = listOf(
        "legal/privacy.html" to "legalPrivacy",
        "legal/terms.html" to "legalTerms",
        "legal/provider.html" to "legalProvider",
        "legal/licences.html" to "legalLicences",
    )

    /**
     * More's rows, as the web app's (renderMore, Android): language,
     * settings (Pro and backup), left-handed mode, train size, the native
     * preview's switch, About, ideas and bugs. Google's map and downloads
     * are the WebView's own and stay there; the Pro row comes with N5.
     */
    fun rows(tx: WebTexts, ui: MoreUi): List<MoreRow> = buildList {
        val s = ui.settings
        val onOff = { on: Boolean -> tx.t(if (on) "moreLeftyOn" else "moreLeftyOff") }
        if (ui.pro != null) add(MoreRow(MoreAction.PRO, "more-pro", "TrainRadar Pro", if (ui.pro) "" else "Pro"))
        // My trips (web renderMore's "trips-btn"): the log, with Pro.
        if (ui.pro != null) add(MoreRow(MoreAction.TRIPS, "trips-btn", tx.t("tripsTitle"), if (ui.pro) "" else "Pro"))
        // The replay (web renderMore's "replay-btn"): every train at a past moment, with Pro.
        if (ui.pro != null && ui.replay) add(MoreRow(MoreAction.REPLAY, "replay-btn", tx.t("replayTitle"), if (ui.pro) "" else "Pro"))
        // Delay alerts (web renderMore's "alerts-btn"): a switch with Pro, else what Pro gives.
        if (ui.pro != null && ui.alerts != null) {
            add(
                if (ui.pro) MoreRow(MoreAction.ALERTS, "alerts-btn", tx.t("moreAlerts"), tx.t(if (ui.alerts) "moreOn" else "moreOff"), sub = if (ui.alerts) tx.t("alertsNote") else null, on = ui.alerts)
                else MoreRow(MoreAction.ALERTS, "alerts-btn", tx.t("moreAlerts"), "Pro"),
            )
        }
        // The home-screen widgets (web renderMore's "widget-btn"): how to add one, with Pro.
        if (ui.pro != null) {
            val how = if (ui.pro && ui.widgetInfo) listOfNotNull(tx.t("moreWidgetHow"), tx.t("nativeSpainOnly").takeIf { ui.country != "es" }).joinToString(" ") else null
            add(MoreRow(MoreAction.WIDGET, "widget-btn", tx.t("moreWidget"), if (ui.pro) "" else "Pro", sub = how))
        }
        add(MoreRow(MoreAction.LANGUAGE, "more-lang", tx.t("moreLanguage"), tx.t("moreLanguageValue")))
        add(MoreRow(MoreAction.SETTINGS, "more-settings", tx.t("moreSettingsPro")))
        add(MoreRow(MoreAction.DOWNLOADS, "more-downloads", tx.t("downloadsTitle")))
        add(MoreRow(MoreAction.LEFTY, "more-lefty", tx.t("moreLefty"), onOff(s.lefty), on = s.lefty))
        add(MoreRow(MoreAction.TRAIN_SIZE, "more-train-size", tx.t("moreTrainSize"), tx.t(MoreSettings.SIZE_LABELS.getValue(s.trainSize))))
        add(MoreRow(MoreAction.ABOUT, "more-about", tx.t("moreAbout")))
        add(MoreRow(MoreAction.FEEDBACK, "more-feedback", tx.t("moreFeedback"), sub = tx.t("moreFeedbackSub"), external = true))
    }

    /** The header's line under the greeting: the live trains now, when known. */
    fun headerLine(tx: WebTexts, ui: MoreUi): String? = ui.liveTrains?.let { tx.t("overviewLive", "n" to it) }

    /** The page's title in the header. */
    fun title(tx: WebTexts, page: MorePage): String = when (page) {
        MorePage.MAIN -> tx.t("moreHello")
        MorePage.LANGS -> tx.t("moreLanguage")
        MorePage.SETTINGS -> tx.t("settingsPro")
        MorePage.ABOUT -> tx.t("moreAbout")
    }

    /** A country's name (web countryName, without the "testing" note). */
    fun countryName(tx: WebTexts, country: String): String =
        tx.t("country" + country.replaceFirstChar { it.uppercase() }).takeIf { !it.startsWith("country") } ?: tx.t("countryEs")

    /** The country's sources and licences (web attribution()): a fixed text of the web's, with links. */
    fun creditKey(country: String): String = if (country == "es") "attribution" else "attribution" + country.replaceFirstChar { it.uppercase() }

    /** The legal pages' addresses on the site; none without a site. */
    fun legalLinks(tx: WebTexts, site: String): List<Pair<String, String>> =
        if (!site.startsWith("https://")) emptyList()
        else LEGAL.map { (path, key) -> tx.t(key) to site.trimEnd('/') + "/" + path }

    /** The message after an import (web onImport). */
    fun importMessage(tx: WebTexts, added: Int, skipped: Int, limit: Int): String =
        tx.t("backupDone", "added" to added) + if (skipped > 0) tx.t("backupSkipped", "skipped" to skipped, "limit" to limit) else ""
}
