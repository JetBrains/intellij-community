package sub

import base.Base

class <caret>Child<X> : Base<X>() {
    // INFO: {"checked": "true"}
    fun f(x: X): List<X> = listOf(x)

    // INFO: {"checked": "true"}
    val first: X? = null
}
