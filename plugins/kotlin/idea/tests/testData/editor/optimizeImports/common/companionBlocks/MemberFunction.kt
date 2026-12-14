// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

import other.Foo.create

class Bar {
    fun use() = create()
}