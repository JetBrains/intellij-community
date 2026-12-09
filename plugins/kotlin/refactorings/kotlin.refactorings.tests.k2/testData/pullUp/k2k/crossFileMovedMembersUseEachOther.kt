package sub

import base.Base

class <caret>Child : Base() {
    // INFO: {"checked": "true"}
    fun foo(n: Nested): Int = bar() + n.x

    // INFO: {"checked": "true"}
    fun bar(): Int = 1

    // INFO: {"checked": "true"}
    class Nested {
        val x = 2
    }
}
