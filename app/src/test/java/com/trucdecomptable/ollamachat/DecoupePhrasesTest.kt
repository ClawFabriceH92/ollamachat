package com.trucdecomptable.ollamachat

import com.trucdecomptable.ollamachat.data.phone.DecoupePhrases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Découpe de la réponse en phrases, pour la synthèse vocale en flux. */
class DecoupePhrasesTest {

    @Test
    fun `deux phrases completes et un reliquat`() {
        val (phrases, reste) = DecoupePhrases.decouper("Bonjour Fabrice. Le dossier est prêt. Il reste")
        assertEquals(listOf("Bonjour Fabrice.", "Le dossier est prêt."), phrases)
        assertEquals("Il reste", reste)
    }

    @Test
    fun `aucune phrase avant le premier point`() {
        val (phrases, reste) = DecoupePhrases.decouper("Le solde du client")
        assertEquals(emptyList<String>(), phrases)
        assertEquals("Le solde du client", reste)
    }

    @Test
    fun `texte accumule delta par delta ne perd rien`() {
        val deltas = listOf("La TVA est un impôt ", "indirect. Elle repose ", "sur le consommateur final.")
        var buffer = ""
        val phrases = mutableListOf<String>()
        for (d in deltas) {
            buffer += d
            val (p, reste) = DecoupePhrases.decouper(buffer)
            phrases += p
            buffer = reste
        }
        // La derniere phrase sans espace final reste dans le tampon : c'est
        // resteFinal qui la restitue a la fin du flux.
        assertEquals(listOf("La TVA est un impôt indirect."), phrases)
        assertEquals("Elle repose sur le consommateur final.", DecoupePhrases.resteFinal(buffer))
    }

    @Test
    fun `ponctuation isolee ignoree`() {
        val (phrases, _) = DecoupePhrases.decouper("Oui. Non. ")
        assertEquals(listOf("Oui.", "Non."), phrases)
    }

    @Test
    fun `reliquat final trop court ignore`() {
        assertNull(DecoupePhrases.resteFinal(" ."))
        assertEquals("Conclusion", DecoupePhrases.resteFinal(" Conclusion "))
    }
}
