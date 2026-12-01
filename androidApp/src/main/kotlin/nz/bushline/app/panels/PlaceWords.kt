package nz.bushline.app.panels

/**
 * DOC's database labels for huts and campsites in plain words. DOC's vocabulary is small and closed;
 * a label not listed here is shown exactly as DOC wrote it.
 */
object PlaceWords {
    /**
     * Every facility label in the live guide (2026-11-26). DOC says only "non-flush" for most hut toilets,
     * not whether it is a long drop, a composting or a vault toilet, so the words claim none of them.
     */
    val FACILITIES = mapOf(
        "Water supply" to "Water",
        "Toilets - non-flush" to "Toilet",
        "Toilets - flush" to "Flush toilet",
        "Toilets" to "Toilet",
        "Mattresses" to "Mattresses",
        "Heating" to "Heating",
        "Cooking" to "Cooking",
        "Lighting" to "Lighting",
        "Water from tap - not treated, boil before use" to "Tap water, boil before drinking",
        "Water from tap - treated, suitable for drinking" to "Drinking water on tap",
        "Water from stream" to "Stream water",
        "Non-powered/tent sites" to "Tent sites",
        "Powered sites" to "Powered sites",
        "Shelter for cooking" to "Cooking shelter",
        "Cookers/electric stove" to "Cookers",
        "BBQ" to "Barbecue",
        "Fire pit/place for campfires (except in fire bans)" to "Fire pit",
        "Shower - cold" to "Cold shower",
        "Shower - hot" to "Hot shower",
        "Wheelchair accessible" to "Wheelchair access",
        "Wheelchair accessible with assistance" to "Wheelchair access with help",
        "Boat launching" to "Boat launching",
        "Jetty" to "Jetty",
        "Phone" to "Phone",
        "Dump station" to "Dump station",
        "Shop" to "Shop",
    )

    /** General labels that say less than a specific one beside them, and the prefix of those specific ones. */
    private val GENERAL = mapOf("Water supply" to "Water from ", "Toilets" to "Toilets - ")

    /** DOC's facilities in plain words, in DOC's order, without a general one a specific one covers, each once. */
    fun facilities(labels: List<String>): List<String> {
        val all = labels.map { it.trim() }.filter { it.isNotEmpty() }
        return all.filterNot { l -> GENERAL[l]?.let { prefix -> all.any { it.startsWith(prefix) } } == true }
            .map { FACILITIES[it] ?: it }
            .distinct()
    }

    /**
     * "Serviced alpine hut" or "Standard campsite", from the guide's category or the national data's kind
     * ("Serviced-Alpine Hut"). Great Walk keeps its capitals: it is a name.
     */
    fun kind(category: String?, campsite: Boolean): String {
        val noun = if (campsite) "campsite" else "hut"
        val c = category?.trim()?.removeSuffix(" Hut")?.removeSuffix(" Campsite")?.replace('-', ' ')?.ifEmpty { null }
            ?: return if (campsite) "DOC campsite" else "DOC hut"
        if (!campsite && c.startsWith("Basic/biv", ignoreCase = true)) return "Basic hut or bivvy"
        if (c.equals("Great Walk", ignoreCase = true)) return "Great Walk $noun"
        // The national data spells one campsite category "Services".
        val words = (if (c.equals("Services", ignoreCase = true)) "Serviced" else c).lowercase().replaceFirstChar(Char::uppercase)
        return if (words.endsWith(noun, ignoreCase = true)) words else "$words $noun"
    }

    /** The booking state as part of a sentence: DOC's two usual phrasings, in its words. */
    fun booking(word: String?): String? = when (word) {
        "Required" -> "bookings required"
        "First come" -> "first come, first served"
        else -> null
    }
}
