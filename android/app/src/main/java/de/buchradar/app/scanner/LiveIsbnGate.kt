package de.buchradar.app.scanner

/**
 * Takes a printed ISBN live once the same number was read in 2 of the last 3 analysed frames.
 * A single frame without a reading (shake, blur) does not reset it; the check digit guards each reading.
 */
internal object LiveIsbnGate {
    const val WINDOW = 3
    const val NEEDED = 2

    fun observe(window: ArrayDeque<String?>, reading: String?): String? {
        window.addLast(reading)
        while (window.size > WINDOW) window.removeFirst()
        val taken = window.filterNotNull().groupingBy { it }.eachCount().entries.firstOrNull { it.value >= NEEDED }?.key
        if (taken != null) window.clear()
        return taken
    }
}
