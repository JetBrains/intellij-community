// "Use 'b' as receiver" "true"
// COMPILER_ARGUMENTS: -Xcontext-parameters
// WITH_STDLIB
// API_VERSION: 2.2
// K2_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER

open class Box<T>(val value: T) {
    fun get(): T = value
}
class StringBox : Box<String>("")

fun Box<String>.test() {
    context(b: StringBox)
    fun local() {
        val s: String = get<caret>()
    }
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddExplicitReceiverFix
