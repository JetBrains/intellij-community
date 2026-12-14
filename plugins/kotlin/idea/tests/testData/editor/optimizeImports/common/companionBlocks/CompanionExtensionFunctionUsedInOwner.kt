// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

import other.ext

class Foo {
    companion {
        val staticUse = ext()
    }

    fun use() = ext()
}
