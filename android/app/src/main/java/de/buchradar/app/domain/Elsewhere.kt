package de.buchradar.app.domain

/**
 * The one short list hint behind the price when another source pays or asks clearly more. Which source and how
 * much is shown only in the book details.
 */
object Elsewhere {
    const val MORE = "Anderswo mehr"
    const val SELLABLE = "Anderswo verkäuflich"

    /** [momoxOfferCents] is null when Momox does not buy; [anySourceAbove] means one source meets its threshold. */
    fun note(momoxOfferCents: Int?, anySourceAbove: Boolean): String? = when {
        !anySourceAbove -> null
        momoxOfferCents == null -> SELLABLE
        else -> MORE
    }
}
