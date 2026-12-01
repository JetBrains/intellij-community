package bar

import foo.B
import foo.helper

val a = helper()

fun make(): B = B()

fun own() = make()
