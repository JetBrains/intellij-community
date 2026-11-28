// "Use 'contextOf<Box<Int>>()' as receiver" "false"
// COMPILER_ARGUMENTS: -Xcontext-parameters
// WITH_STDLIB
// API_VERSION: 2.2
// K2_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER
// K2_AFTER_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER

class Box<T>(val value: T) {
    fun get(): T = value
}

fun Box<String>.test() {
    context(_: Box<Int>)
    fun local() {
        val s: String = ge<caret>t()
    }
}
