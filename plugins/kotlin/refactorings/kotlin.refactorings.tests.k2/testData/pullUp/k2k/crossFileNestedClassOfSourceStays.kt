package sub

import base.Base

class <caret>Child : Base() {
    // INFO: {"checked": "true"}
    fun make(): Inner = Inner()

    class Inner
}
