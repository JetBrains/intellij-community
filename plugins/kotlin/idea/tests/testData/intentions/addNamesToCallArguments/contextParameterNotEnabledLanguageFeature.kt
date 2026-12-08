// COMPILER_ARGUMENTS: -Xcontext-parameters
// IS_APPLICABLE: false
// K2_ERROR: NO_CONTEXT_ARGUMENT
// K2_ERROR: TOO_MANY_ARGUMENTS


context(s: String)
fun foo(a: Int) {}

fun main() {
    foo(<caret>1, "")
}
