package de.buchradar.app

import java.text.NumberFormat
import java.util.Locale

/**
 * Pure decision for "Paket lohnt sich": after an automatic background run, a buyer in the sales plan (never Momox,
 * which has its own threshold notice) whose package is worthwhile for the first time — the buyer's minimum reached and
 * the payout after shipping at least [minNetCents] (the "Mindestwert" setting, never below [MIN_NET_CENTS]). Each buyer is reported once until it falls below again (hysteresis); several at once
 * become one summary. No book titles.
 */
object PackageNotificationRules {
    data class Package(val buyer: String, val label: String, val books: Int, val netCents: Int, val reached: Boolean) {
        fun worthwhile(minNetCents: Int) = buyer != "momox" && reached && netCents >= minNetCents.coerceAtLeast(1)
    }

    /** A few cents are no reason to pack a parcel: without a "Mindestwert" setting a package needs at least 5 €. */
    const val MIN_NET_CENTS = 500

    /** The notification threshold of the settings ("Ab 10 €" / "Ab 15 €"), else [MIN_NET_CENTS]. */
    fun minNetCents(thresholdOn: Boolean, thresholdCents: Int) = if (thresholdOn) maxOf(thresholdCents, MIN_NET_CENTS) else MIN_NET_CENTS
    data class Notice(val title: String, val text: String, val buyer: String?)
    data class Decision(val notice: Notice?, val reported: Set<String>)

    fun decide(packages: List<Package>, reported: Set<String>, enabled: Boolean, permitted: Boolean, minNetCents: Int = MIN_NET_CENTS): Decision {
        val worthwhile = packages.filter { it.worthwhile(minNetCents) }
        val now = worthwhile.map { it.buyer }.toSet()
        // Buyers that dropped below are forgotten, so they can be reported again later.
        val fresh = worthwhile.filter { it.buyer !in reported }
        if (!enabled || !permitted || fresh.isEmpty()) return Decision(null, reported.intersect(now))
        val notice = if (fresh.size == 1) fresh.single().let { p ->
            Notice("Paket für ${p.label} lohnt sich", "${books(p.books)}, ${euro(p.netCents)}", p.buyer)
        } else Notice("${fresh.size} Pakete lohnen sich", fresh.joinToString(", ") { "${it.label} ${euro(it.netCents)}" }, null)
        return Decision(notice, reported.intersect(now) + fresh.map { it.buyer })
    }

    private fun books(n: Int) = if (n == 1) "1 Buch" else "$n Bücher"
    private fun euro(cents: Int) = NumberFormat.getCurrencyInstance(Locale.GERMANY).format(cents / 100.0).replace(' ', ' ')
}
