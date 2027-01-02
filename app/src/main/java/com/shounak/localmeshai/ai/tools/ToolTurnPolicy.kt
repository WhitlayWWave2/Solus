package com.shounak.localmeshai.ai.tools

/** Only skip schemas when the entire latest user message is a greeting. */
internal object ToolTurnPolicy {
    private val greetings = setOf(
        "hi", "hi there", "hello", "hello there", "hey", "hey there",
        "yo", "sup", "howdy", "greetings",
        "good morning", "good afternoon", "good evening",
        "hola", "hola que tal", "que tal", "buenas", "buenos dias", "buenas tardes", "buenas noches",
        "how are you", "how are you doing", "what's up", "whats up",
        "thanks", "thank you", "gracias", "ok", "okay", "bye", "goodbye", "adios"
    )

    fun needsTools(messages: List<Pair<String, String>>): Boolean {
        val latest = messages.lastOrNull { it.first == "user" }?.second ?: return true
        val normalized = latest
            .trim()
            .trimEnd('!', '.', '?', ',', ' ')
            .replace(Regex("""\s+"""), " ")
            .lowercase(java.util.Locale.ROOT)
        return normalized !in greetings
    }
}
