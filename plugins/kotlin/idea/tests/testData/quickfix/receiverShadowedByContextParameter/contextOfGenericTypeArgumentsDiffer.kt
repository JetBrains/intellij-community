// "Use 'contextOf<Box<String>>()' as receiver" "true"
// COMPILER_ARGUMENTS: -Xcontext-parameters
// WITH_STDLIB
// API_VERSION: 2.2
// K2_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER

class Box<T> {
    fun bar() {
    }
}

fun Box<String>.test() {
    context(_: Box<String>, _: Box<Int>)
    fun local() {
        ba<caret>r()
    }
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddExplicitReceiverFix
