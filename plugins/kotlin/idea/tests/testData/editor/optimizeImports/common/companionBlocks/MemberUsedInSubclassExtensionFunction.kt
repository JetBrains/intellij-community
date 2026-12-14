// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

import other.Base
import other.Base.create

class Derived : Base()

fun Derived.use() = create()
