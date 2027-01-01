package com.nico.pixelprocam

/**
 * Ogni modalità, dietro e davanti, ricorda le sue scelte (Kotlin puro): il timer messo in Ritratto non si ritrova in Notturna, il
 * 16:9 delle foto non tocca i selfie, e i video hanno ognuno la propria risoluzione.
 */
class ModeChoices {

    /**
     * [flash], [macro] = posizione nell'elenco delle scelte; [fps] = immagini al secondo del video; [steady] = stabilizzazione del
     * video; [far] = in Notturna, fuoco fermo sul paesaggio.
     */
    data class Choice(
        val flash: Int = 0, val timer: Int = 0, val wide: Boolean = false, val uhd: Boolean = true, val fps: Int = 60,
        val hdr: Boolean = false, val macro: Int = 1, val steady: Boolean = true, val far: Boolean = false
    )

    private val kept = HashMap<String, Choice>()

    operator fun get(section: String): Choice? = kept[section]

    operator fun set(section: String, choice: Choice) {
        kept[section] = choice
    }

    /** Riaprendo l'app la macro torna automatica ovunque. */
    fun resetMacro(auto: Int) {
        for ((k, c) in kept) kept[k] = c.copy(macro = auto)
    }

    /** Torcia e macro non si salvano: valgono finché si usa l'app. [torch] = la posizione della torcia nell'elenco del flash. */
    fun save(torch: Int): String = kept.entries.sortedBy { it.key }.joinToString("|") { (k, c) ->
        listOf(
            k, if (c.flash == torch) 0 else c.flash, c.timer, if (c.wide) 1 else 0, if (c.uhd) 1 else 0, c.fps, if (c.hdr) 1 else 0,
            if (c.steady) 1 else 0, if (c.far) 1 else 0
        ).joinToString(";")
    }

    fun restore(text: String) {
        for (part in text.split('|')) {
            val f = part.split(';')
            // Le prime versioni ne scrivevano sette: il resto prende i valori di partenza
            if (f.size != 7 && f.size != 9 || f[0].isEmpty()) continue
            val n = f.drop(1).map { it.toIntOrNull() ?: return@map -1 }
            if (n.any { it < 0 }) continue
            kept[f[0]] = Choice(
                n[0], n[1], n[2] == 1, n[3] == 1, n[4], n[5] == 1,
                steady = n.getOrElse(6) { 1 } == 1, far = n.getOrElse(7) { 0 } == 1
            )
        }
    }

    companion object {
        fun section(front: Boolean, video: Boolean, mode: String): String = (if (front) "davanti" else "dietro") + (if (video) " video " else " foto ") + mode
    }
}
