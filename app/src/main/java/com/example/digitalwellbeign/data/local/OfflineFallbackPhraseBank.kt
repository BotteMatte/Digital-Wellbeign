package com.example.digitalwellbeign.data.local

/**
 * Banco statico locale di 24 template italiani di positive mind-wandering (8 DAY, 8 NIGHT, 8 ANY),
 * usato quando la cache Room è vuota (nessuna chiave BYOK, offline o errore API).
 * Nessuna chiamata di rete; idratazione deterministica di `{topic}` e `{place}`.
 */
object OfflineFallbackPhraseBank {

    const val SLOT_DAY = "DAY"
    const val SLOT_NIGHT = "NIGHT"
    const val SLOT_ANY = "ANY"

    data class FallbackTemplate(
        val timeSlot: String,
        val text: String
    ) {
        val requiresTopic: Boolean get() = text.contains("{topic}")
        val requiresPlace: Boolean get() = text.contains("{place}")
    }

    val TEMPLATES: List<FallbackTemplate> = listOf(
        // 8 DAY templates ([08:00, 20:00))
        FallbackTemplate(SLOT_DAY, "Hai qualche minuto libero ora: che piccolo passo potresti fare oggi legato a {topic}?"),
        FallbackTemplate(SLOT_DAY, "Invece di scorrere ancora, potresti dedicare 10 minuti pratici a {topic}."),
        FallbackTemplate(SLOT_DAY, "C'è un posto vicino a {place} dove ti piacerebbe vivere dal vivo qualcosa legato a {topic}?"),
        FallbackTemplate(SLOT_DAY, "Qual è un'attività all'aperto o manuale su {topic} che potresti fare oggi vicino a {place}?"),
        FallbackTemplate(SLOT_DAY, "Pensa a un progetto o un'idea su {topic} che rimandi da giorni: da dove potresti iniziare oggi?"),
        FallbackTemplate(SLOT_DAY, "Se avessi mezz'ora tutta per te oggi, cosa faresti nel mondo reale legato a {topic}?"),
        FallbackTemplate(SLOT_DAY, "Fai una pausa breve dallo schermo: un bicchiere d'acqua e due passi possono ricaricarti subito."),
        FallbackTemplate(SLOT_DAY, "Qual è una piccola cosa piacevole che puoi fare offline nei prossimi 15 minuti?"),

        // 8 NIGHT templates ([20:00, 08:00))
        FallbackTemplate(SLOT_NIGHT, "Stasera puoi staccare con calma: quale idea legata a {topic} ti piacerebbe pianificare per domani?"),
        FallbackTemplate(SLOT_NIGHT, "Prima di dormire, qual è il ricordo più bello che hai vissuto legato a {topic}?"),
        FallbackTemplate(SLOT_NIGHT, "Potresti immaginare la tua prossima uscita o esperienza su {topic} vicino a {place}."),
        FallbackTemplate(SLOT_NIGHT, "Qual è una cosa nuova su {topic} che ti incuriosirebbe esplorare nei prossimi giorni?"),
        FallbackTemplate(SLOT_NIGHT, "Se dovessi consigliare a un amico un libro, un percorso o un'idea su {topic}, cosa sceglieresti?"),
        FallbackTemplate(SLOT_NIGHT, "Pensa a un momento rilassante che puoi preparare per domani, magari dedicato a {topic}."),
        FallbackTemplate(SLOT_NIGHT, "La giornata è quasi finita: cosa ti aiuterebbe a chiuderla in modo più sereno senza schermo?"),
        FallbackTemplate(SLOT_NIGHT, "Lascia riposare gli occhi per qualche minuto e lascia vagare la mente su qualcosa di bello per domani."),

        // 8 ANY templates (valid in both windows)
        FallbackTemplate(SLOT_ANY, "Qual è l'aspetto di {topic} che ti dà più energia quando lo vivi fuori dallo schermo?"),
        FallbackTemplate(SLOT_ANY, "Se potessi imparare una nuova abilità legata a {topic} questo mese, quale sarebbe?"),
        FallbackTemplate(SLOT_ANY, "C'è qualcuno con cui ti farebbe piacere condividere un'esperienza legata a {topic}?"),
        FallbackTemplate(SLOT_ANY, "Ripensa all'ultima volta in cui {topic} ti ha fatto perdere la cognizione del tempo in modo positivo."),
        FallbackTemplate(SLOT_ANY, "Qual è un luogo speciale vicino a {place} che vorresti rivedere o scoprire presto?"),
        FallbackTemplate(SLOT_ANY, "Immagina il prossimo fine settimana: quale spazio potresti ritagliare per {topic}?"),
        FallbackTemplate(SLOT_ANY, "Fermati un respiro: c'è una persona a cui potresti scrivere un messaggio genuino invece di scorrere?"),
        FallbackTemplate(SLOT_ANY, "Cosa ti piacerebbe ricordare di questa giornata quando ci ripenserai stasera?")
    )

    fun selectFallback(
        slot: String,
        topic: String?,
        location: String?,
        cursorIndex: Int
    ): String {
        val cleanTopic = topic?.trim()?.takeIf { it.isNotEmpty() }
        val cleanLocation = location?.trim()?.takeIf { it.isNotEmpty() }

        val slotMatched = TEMPLATES.filter {
            (it.timeSlot == slot || it.timeSlot == SLOT_ANY) &&
                (!it.requiresTopic || cleanTopic != null) &&
                (!it.requiresPlace || cleanLocation != null)
        }
        val pool = slotMatched.ifEmpty {
            TEMPLATES.filter {
                (!it.requiresTopic || cleanTopic != null) &&
                    (!it.requiresPlace || cleanLocation != null)
            }
        }

        val safeIndex = Math.floorMod(cursorIndex, pool.size)
        var text = pool[safeIndex].text
        if (cleanTopic != null) {
            text = text.replace("{topic}", cleanTopic)
        }
        if (cleanLocation != null) {
            text = text.replace("{place}", cleanLocation)
        }
        return text
    }
}
