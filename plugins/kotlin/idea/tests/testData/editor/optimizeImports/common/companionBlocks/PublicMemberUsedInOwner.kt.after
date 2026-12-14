// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

class Foo {
    companion {
        fun create() = 1
        val staticUse = create()
    }

    fun use() = create()
}
