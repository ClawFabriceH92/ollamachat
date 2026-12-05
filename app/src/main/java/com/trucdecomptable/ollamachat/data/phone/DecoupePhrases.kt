package com.trucdecomptable.ollamachat.data.phone

/**
 * Découpe un flux de texte en phrases complètes, pour lancer la synthèse au fur
 * et à mesure de la génération au lieu d'attendre la fin de la réponse.
 *
 * Fonction pure, testable en JVM : aucune dépendance Android.
 */
object DecoupePhrases {

    /**
     * Renvoie les phrases terminées et le reliquat non terminé.
     *
     * Une phrase se termine sur `.`, `!`, `?` ou `…` suivi d'un espace. Les
     * fragments de moins de trois caractères sont ignorés (ponctuation isolée,
     * puce « - »), et le reliquat doit être réinjecté au prochain delta.
     */
    fun decouper(texte: String): Pair<List<String>, String> {
        val phrases = mutableListOf<String>()
        var debut = 0
        for (i in 0 until texte.length - 1) {
            val c = texte[i]
            if ((c == '.' || c == '!' || c == '?' || c == '…') && texte[i + 1] == ' ') {
                val phrase = texte.substring(debut, i + 1).trim()
                if (phrase.length >= 3) phrases += phrase
                debut = i + 2
            }
        }
        return phrases to texte.substring(debut)
    }

    /** Dernier nettoyage : le reliquat final devient une phrase s'il a du contenu. */
    fun resteFinal(reliquat: String): String? =
        reliquat.trim().takeIf { it.length >= 3 }
}
