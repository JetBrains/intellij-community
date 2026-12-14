// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

import other.Foo.Companion.fromObject
import other.Foo.fromBlock

val x = fromObject() + fromBlock()