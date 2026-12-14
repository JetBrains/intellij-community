// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

import other.Base
import other.ext

class Derived : Base() {
    companion {
        val staticUse = Base.ext()
    }

    fun use() = Base.ext()
}
