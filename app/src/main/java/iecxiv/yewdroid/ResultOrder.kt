package iecxiv.yewdroid

private val AGE = Regex("(\\d+)\\s+(second|minute|hour|day|week|month|year)", RegexOption.IGNORE_CASE)

/** Approximate age in hours from YouTube's relative date text ("3 weeks ago"); null when it cannot be read. */
private fun approxAgeHours(text: String): Double? {
    val match = AGE.find(text) ?: return null
    val amount = match.groupValues[1].toDouble()
    val unit = when (match.groupValues[2].lowercase()) {
        "second" -> 1.0 / 3600
        "minute" -> 1.0 / 60
        "hour" -> 1.0
        "day" -> 24.0
        "week" -> 24.0 * 7
        "month" -> 24.0 * 30
        else -> 24.0 * 365
    }
    return amount * unit
}

/**
 * Sorts the loaded search results like the ORDER setting of yewtube. Unknown dates or views go last;
 * "relevance", "rating" (no data available) and unrecognised values keep the original order.
 */
fun sortResults(items: List<NpItem>, order: String?): List<NpItem> = when (order?.lowercase()) {
    "date" -> items.sortedWith(compareBy(nullsLast<Double>()) { approxAgeHours(it.date) })
    "views" -> items.sortedByDescending { it.views }
    "title" -> items.sortedBy { it.title.lowercase() }
    else -> items
}
