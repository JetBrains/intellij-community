package shop

import kotlin.math.max
import kotlin.math.min

fun priceOf(item: Item): Int = max(0, item.price)
