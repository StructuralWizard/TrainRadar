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
    val osmMap get() = pick("Mapa de OpenStreetMap", "OpenStreetMap map", "Mapa do OpenStreetMap", "OpenStreetMap の地図")
    val osmOnly get() = pick(
        "Sin conexión o sin el mapa de Google: se muestra el de OpenStreetMap.",
        "Offline, or Google's map isn't available: showing OpenStreetMap's.",
        "Sem ligação ou sem o mapa do Google: mostra-se o do OpenStreetMap.",
        "オフライン、または Google マップを使えないため、OpenStreetMap の地図を表示しています。",
    )

    // The layer matrix (web/js/i18n.js: showCommuter, kindHighSpeed…).
    val colLines get() = lines
    val colStations get() = stations
    val colTrains get() = pick("Trenes", "Trains", "Comboios", "列車")
    val stopped get() = pick("Trenes detenidos entre estaciones", "Trains stopped between stations", "Comboios parados entre estações", "駅間で停車中の列車")
    val scheduled get() = pick("Trenes según horario", "Timetable-only trains", "Comboios por horário", "時刻表のみの列車")

    /** A matrix row's name (layermatrix.js rows; the UK's own names as they are). */
    fun row(key: String, spain: Boolean): String = when (key) {
        "commuter" -> if (spain) "Cercanías" else pick("Trenes suburbanos", "Suburban trains", "Comboios suburbanos", "近郊列車")
        "av" -> pick("Alta velocidad", "High speed", "Alta velocidade", "高速列車")
        "ld" -> pick("Larga distancia", "Long distance", "Longo curso", "長距離列車")
        "md" -> pick("Regionales", "Regional", "Regionais", "地域列車")
        "nr" -> "National Rail"
        "lo" -> "Overground"
        "xr" -> "Elizabeth line"
        "tube" -> pick("Metro", "Underground", "Metro", "地下鉄")
        "dlr" -> "DLR"
        "tram" -> pick("Tranvías", "Trams", "Elétricos", "トラム")
        else -> key
    }

    // My location, near you, am I on this train (web/js/i18n.js).
    val myLocation get() = pick("Mi ubicación", "My location", "A minha localização", "現在地")
    val locationOff get() = pick("Desactivar mi ubicación", "Turn off my location", "Desligar a minha localização", "現在地をオフにする")
    // Brand states and the search panel (docs/design/brand/PROMPT_BRAND_MOTION.md, steps 4 and 7).
    val pinging get() = pick("Buscando los trenes…", "Pinging the trains…", "A procurar os comboios…", "列車を探しています…")
    val noSignal get() = pick("Sin señal. Mostrando el horario.", "No signal. Showing the timetable.", "Sem sinal. A mostrar o horário.", "電波がありません。時刻表で表示しています。")
    val tileTrains get() = pick("Trenes", "Trains", "Comboios", "列車")
    val tileNearby get() = pick("Cerca ahora", "Nearby now", "Perto agora", "近くの列車")

    /** The empty search's hint: Spain's has a train and a station to try. */
    fun searchTry(spain: Boolean): String = if (spain) {
        pick("Prueba «AVE 03063» o «Atocha»", "Try ‘AVE 03063’ or ‘Atocha’", "Experimente «AVE 03063» ou «Atocha»", "「AVE 03063」や「Atocha」で検索")
    } else {
        pick("Prueba un número de tren o una estación", "Try a train number or a station", "Experimente um número de comboio ou uma estação", "列車番号や駅名で検索")
    }

    val locating get() = pick("Buscando tu ubicación…", "Finding your location…", "A obter a sua localização…", "現在地を取得中…")
    val locationDenied get() = pick(
        "Permiso de ubicación denegado. Puedes activarlo en los ajustes del teléfono. El resto del mapa funciona igual.",
        "Location permission denied. You can allow it in the phone's settings. The rest of the map works as usual.",
        "Permissão de localização recusada. Pode autorizá-la nas definições do telemóvel. O resto do mapa funciona normalmente.",
        "位置情報の許可が拒否されました。端末の設定で許可できます。地図のその他の機能は通常どおり使えます。",
    )
    val locationPhoneOff get() = pick(
        "La ubicación del teléfono está desactivada. Actívala para ver dónde estás.",
        "Location is off on this phone. Turn it on to see where you are.",
        "A localização está desativada neste telemóvel. Ative-a para ver onde está.",
        "この端末の位置情報がオフになっています。現在地を表示するにはオンにしてください。",
    )
    val nearYou get() = pick("Cerca de ti", "Near you", "Perto de si", "現在地周辺")
    val onboardTitle get() = pick("¿Voy en este tren?", "Am I on this train?", "Estou neste comboio?", "この列車に乗っていますか？")
    val onboardStationary get() = pick(
        "Pareces estar parado. Lo comprobaré cuando te muevas.",
        "You seem to be standing still. I'll check once you're moving.",
        "Parece estar parado. Verifico quando estiver em movimento.",
        "止まっているようです。動き出したら確認します。",
    )
    val onboardNone get() = pick("Ningún tren se mueve contigo.", "No train is moving with you.", "Nenhum comboio se desloca consigo.", "あなたと一緒に動いている列車はありません。")

    fun onboardCollecting(s: Int): String = pick(
        "Observando tu movimiento ({s} s)…", "Watching how you move ({s} s)…", "A observar como se desloca ({s} s)…", "移動状況を確認中（{s}秒）…",
    ).replace("{s}", s.toString())

    fun onboardMatch(train: String, conf: String): String = pick(
        "Probablemente vas en {train} ({conf}).", "You're probably on {train} ({conf}).", "Provavelmente está no {train} ({conf}).", "おそらく{train}に乗っています（{conf}）。",
    ).replace("{train}", train).replace("{conf}", conf)

    fun onboardAmbiguous(trains: String): String = pick(
        "Podrías ir en {trains}. Aún no puedo distinguirlos.", "You could be on {trains}. I can't tell them apart yet.",
        "Pode estar no {trains}. Ainda não consigo distingui-los.", "{trains}のいずれかに乗っている可能性があります。まだ判別できません。",
    ).replace("{trains}", trains)

    fun confidence(c: String): String = when (c) {
        "high" -> pick("confianza alta", "high confidence", "confiança alta", "信頼度 高")
        "medium" -> pick("confianza media", "medium confidence", "confiança média", "信頼度 中")
        else -> pick("confianza baja", "low confidence", "confiança baixa", "信頼度 低")
    }

    /** "350 m", "2.4 km" (km with one decimal under 10). */
    fun distance(m: Double): String = if (m < 1000) "${Math.round(m / 10) * 10} m" else if (m < 10_000) String.format(java.util.Locale.ROOT, "%.1f km", m / 1000) else "${Math.round(m / 1000)} km"

    fun trains(n: Int): String = pick("%d trenes", "%d trains", "%d comboios", "%d 本の列車").format(n)
    fun updated(time: String): String = pick("Actualizado %s", "Updated %s", "Atualizado %s", "%s 更新").format(time)
    fun late(minutes: Int): String = pick("%d min de retraso", "%d min late", "%d min de atraso", "%d 分遅れ").format(minutes)
    fun train(number: String): String = pick("Tren %s", "Train %s", "Comboio %s", "列車 %s").format(number)
    fun platform(p: String): String = pick("Vía %s", "Platform %s", "Linha %s", "%s 番線").format(p)
}
