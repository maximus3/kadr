package dev.frame.app

fun Episode.following(available: List<Episode>): Episode? {
    val s = season.toIntOrNull() ?: return null
    val n = number.toIntOrNull() ?: return null
    if (available.none { it.season.toIntOrNull() == s && it.number.toIntOrNull() == n }) return null
    if (n == Int.MAX_VALUE || s == Int.MAX_VALUE) return null
    val later = available.filter { it.season.toIntOrNull() == s && (it.number.toIntOrNull() ?: 0) > n }
    // A missing episode is a gap, not a season finale.
    if (later.isNotEmpty()) return later.find { it.number.toIntOrNull() == n + 1 }
    return available.find { it.season.toIntOrNull() == s + 1 && it.number.toIntOrNull() == 1 }
}

fun List<Source>.exactQuality(quality: String) = firstOrNull {
    it.quality.trim().equals(quality.trim(), ignoreCase = true)
}


fun selectedEpisodes(available: List<Episode>, season: String, selected: Set<String>) =
    available.asSequence().filter { it.season == season && it.number in selected }
        .distinct().sortedBy { it.number.toIntOrNull() ?: Int.MAX_VALUE }.toList()
