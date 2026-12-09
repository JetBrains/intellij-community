package sub

import base.Base
import helper.Helper

class <caret>Child : Base() {
    // INFO: {"checked": "true"}
    val items: Map<String, Helper> = emptyMap()

    // INFO: {"checked": "true"}
    fun create(): Helper {
        val local: Helper = Helper()
        return local
    }
}
