package sub

import base.Base

class <caret>Child : Base() {
    // INFO: {"checked": "true"}
    fun foo(): Int = super.bar()
}
