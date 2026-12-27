// COMPILER_ARGUMENTS: -Xcontext-parameters
class A1(val v: String)
class B1(val v: String)

context(a: A1)
fun useA(): String = a.v

fun c1(a: A1, b: B1): String = <caret>context(b = b, a = a) { useA() }
