// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
package main

import other.Foo.bar as unusedAlias
import other.Foo.foo as fooAlias

val x = fooAlias