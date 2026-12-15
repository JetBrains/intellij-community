package shop

import kotlin.math.max

fun priceOf(lineItem: LineItem): Int = max(0, lineItem.price)
