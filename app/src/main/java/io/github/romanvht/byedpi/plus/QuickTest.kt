package io.github.romanvht.byedpi.plus

/**
 * Two-stage strategy test: every strategy is first screened on a small sample with sites
 * of every domain list, then only the best ones are tested on all sites.
 */
object QuickTest {
    const val PREF_ENABLED = "byedpi_proxytest_quick"
    const val PREF_FINALISTS = "byedpi_proxytest_quick_finalists"
    const val DEFAULT_FINALISTS = 10
    const val SAMPLE_PER_LIST = 2
    const val MAX_SAMPLE = 16

    /** A few sites of every list, so that each service takes part in the screening */
    fun sample(lists: List<List<String>>): List<String> {
        val picked = LinkedHashSet<String>()
        for (list in lists) {
            list.map { it.trim() }.filter { it.isNotEmpty() && it !in picked }.take(SAMPLE_PER_LIST).forEach { picked += it }
        }
        return picked.take(MAX_SAMPLE)
    }

    /** Indices of the strategies that go to the full test, in their original order */
    fun finalists(scores: List<Int>, count: Int): List<Int> =
        scores.indices
            .filter { scores[it] > 0 }
            .sortedWith(compareByDescending<Int> { scores[it] }.thenBy { it })
            .take(count.coerceAtLeast(1))
            .sorted()

    /** The screening pays off only when it removes a noticeable part of the work */
    fun worthIt(strategies: Int, sample: Int, sites: Int, finalists: Int): Boolean =
        sample in 1 until sites && strategies > finalists
}
