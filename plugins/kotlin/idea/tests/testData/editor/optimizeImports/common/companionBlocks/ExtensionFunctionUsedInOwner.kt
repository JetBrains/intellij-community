// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

import other.ext

class Foo {
    fun use() = ext()
}
