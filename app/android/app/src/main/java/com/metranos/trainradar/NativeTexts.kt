package com.metranos.trainradar

/**
 * The native screens' texts in the language chosen in the app, through
 * [Tr] (Spanish, English, Portuguese and Japanese written here; the other
 * languages from TrTable by the English text, else English). Step N0 has a
 * handful; the plan (docs/plan-native-android.md) generates Android string
 * resources from web/js/i18n*.js for the screens that follow.
 */
class NativeTexts(private val lang: String) {
    private fun pick(es: String, en: String, pt: String, ja: String): String = Tr.pick(lang, es, en, pt, ja)

    val title get() = pick("Vista previa nativa", "Native preview", "Pré-visualização nativa", "ネイティブ版プレビュー")
    val loading get() = pick("Cargando trenes…", "Loading trains…", "A carregar comboios…", "列車を読み込み中…")
    val offline get() = pick("Sin conexión; reintentando", "No connection; trying again", "Sem ligação; a tentar de novo", "接続できません。再試行中")
    val onTime get() = pick("En hora", "On time", "À hora", "定刻")
    val cancelled get() = pick("Cancelado", "Cancelled", "Cancelado", "運休")
    val noData get() = pick("Sin datos de retraso", "No delay data", "Sem dados de atraso", "遅延情報なし")
    val back get() = pick("Volver", "Back", "Voltar", "戻る")
    val noMap get() = pick(
        "El mapa de Google no está disponible en este teléfono: los trenes, en lista.",
        "Google's map isn't available on this phone: the trains as a list.",
        "O mapa do Google não está disponível neste telemóvel: os comboios em lista.",
        "この端末では Google マップを使えません。列車を一覧で表示します。",
    )

    val layers get() = pick("Capas", "Layers", "Camadas", "レイヤー")
    val track get() = pick("Vías", "Track", "Linhas férreas", "線路")
    val lines get() = pick("Líneas", "Lines", "Linhas", "路線")
    val stations get() = pick("Estaciones", "Stations", "Estações", "駅")
    val satellite get() = pick("Satélite", "Satellite", "Satélite", "航空写真")

    fun trains(n: Int): String = pick("%d trenes", "%d trains", "%d comboios", "%d 本の列車").format(n)
    fun updated(time: String): String = pick("Actualizado %s", "Updated %s", "Atualizado %s", "%s 更新").format(time)
    fun late(minutes: Int): String = pick("%d min de retraso", "%d min late", "%d min de atraso", "%d 分遅れ").format(minutes)
    fun train(number: String): String = pick("Tren %s", "Train %s", "Comboio %s", "列車 %s").format(number)
    fun platform(p: String): String = pick("Vía %s", "Platform %s", "Linha %s", "%s 番線").format(p)
}
