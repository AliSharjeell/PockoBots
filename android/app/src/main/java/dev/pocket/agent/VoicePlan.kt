package dev.pocket.agent

/**
 * The parts of the voice that can be decided without a phone.
 *
 * A reply is cut by script, so Arabic is spoken by an Arabic voice and the Latin part by an English
 * or French one. The best voice for a language is chosen from the voices the phone has, and it is
 * always a voice that works without the network.
 */
object VoicePlan {
    const val ARABIC = "ar"
    const val ENGLISH = "en"
    const val FRENCH = "fr"
    const val AUTOMATIC = "auto"

    const val MESSAGE_NO_VOICE = "No offline voice for this language is installed. Add one in Android text-to-speech settings."

    /** One piece of a reply, with the language it is spoken in. */
    data class Segment(val text: String, val language: String)

    /** A voice the phone offers, in the shape the choice reads it. */
    data class Choice(val name: String, val language: String, val local: Boolean, val quality: Int)

    private val FRENCH_WORDS = setOf(
        "le", "la", "les", "un", "une", "des", "et", "est", "pour", "avec", "vous", "nous",
        "je", "tu", "il", "elle", "on", "ce", "cette", "dans", "sur", "pas", "que", "qui",
        "bonjour", "merci", "oui", "non", "aujourd", "hui", "fichier", "projet", "ecran",
        "écran", "demain", "tres", "très", "bien", "tout", "aussi", "mais", "votre", "notre"
    )

    private fun isArabic(code: Int): Boolean =
        code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0x08A0..0x08FF ||
            code in 0xFB50..0xFDFF || code in 0xFE70..0xFEFF

    private fun isLatin(code: Int): Boolean =
        code in 0x0041..0x005A || code in 0x0061..0x007A || code in 0x00C0..0x024F

    private fun scriptOf(code: Int): String? = when {
        isArabic(code) -> ARABIC
        isLatin(code) -> ENGLISH
        else -> null
    }

    /** The words of a Latin run, in the form the French check reads. */
    private fun words(text: String): List<String> =
        text.split(Regex("[^\\p{L}']+")).map { it.lowercase().replace("’", "'") }.filter { it.isNotEmpty() }

    /** Whether a Latin run is French. A short answer with one French word is enough. */
    private fun looksFrench(text: String): Boolean {
        val list = words(text)
        if (list.isEmpty()) return false
        val hits = list.count { FRENCH_WORDS.contains(it) }
        return hits > 0 && hits * 3 >= list.size.coerceAtLeast(1)
    }

    /**
     * Cuts a reply into the pieces each voice speaks.
     *
     * Digits, punctuation and spaces stay with the piece they are next to, so no number is lost.
     */
    @JvmStatic
    fun segment(text: String): List<Segment> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        val pieces = ArrayList<Segment>()
        val run = StringBuilder()
        var runScript: String? = null
        var pending = StringBuilder()

        fun flush() {
            if (run.isEmpty()) return
            val body = (pending.toString() + run.toString()).trim()
            if (body.isNotEmpty()) {
                val language = if (runScript == ARABIC) ARABIC else if (looksFrench(body)) FRENCH else ENGLISH
                pieces.add(Segment(body, language))
            }
            run.setLength(0)
            pending = StringBuilder()
            runScript = null
        }

        for (character in clean) {
            val script = scriptOf(character.code)
            if (script == null) {
                // Punctuation and digits belong to the piece that is being built.
                if (runScript != null) run.append(character) else pending.append(character)
                continue
            }
            if (runScript != null && runScript != script) flush()
            runScript = script
            run.append(character)
        }
        flush()
        return pieces
    }

    /**
     * The best voice for a language.
     *
     * A local voice comes before a network one, because a phone without the network must still
     * speak. Among local voices, the highest quality wins, and the name breaks a tie so the same
     * phone always picks the same voice.
     */
    @JvmStatic
    fun bestVoice(choices: List<Choice>, language: String): Choice? {
        val forLanguage = choices.filter { it.language == language }
        if (forLanguage.isEmpty()) return null
        val locals = forLanguage.filter { it.local }
        val pool = if (locals.isNotEmpty()) locals else forLanguage
        return pool.sortedWith(compareByDescending<Choice> { it.quality }.thenBy { it.name }).first()
    }

    /** A speech rate the engine accepts, so a wrong number cannot make the voice silent or strange. */
    @JvmStatic
    fun speechRate(value: Float): Float = value.coerceIn(0.5f, 2.0f)

    /** The locale the recognizer hears: Arabic when the phone speaks Arabic, English otherwise. */
    @JvmStatic
    fun recognizerLanguage(phoneLanguage: String): String =
        if (phoneLanguage.lowercase().startsWith("ar")) ARABIC else ENGLISH

    /** What every piece of a reply is spoken as, when the owner chose one language in Settings. */
    @JvmStatic
    fun withLanguage(segments: List<Segment>, language: String): List<Segment> =
        if (language.isEmpty() || language == AUTOMATIC) segments else segments.map { Segment(it.text, language) }
}
