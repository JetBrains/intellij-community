package sub

import base.Base

class <caret>Child : Base() {
    // INFO: {"checked": "true"}
    fun foo(): Int = bar() + limit

    companion object {
        // INFO: {"checked": "true"}
        fun bar(): Int = 1

        const val limit = 2
    }
}
