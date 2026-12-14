// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

import other.Foo

companion fun Foo.use() = create()
