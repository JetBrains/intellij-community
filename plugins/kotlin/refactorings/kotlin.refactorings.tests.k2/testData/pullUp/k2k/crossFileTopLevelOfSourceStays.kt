package sub

import base.Base

typealias Id = Int

fun helper(): Int = 1

class <caret>Child : Base() {
    // INFO: {"checked": "true"}
    fun f(id: Id): Int = id + helper()
}
