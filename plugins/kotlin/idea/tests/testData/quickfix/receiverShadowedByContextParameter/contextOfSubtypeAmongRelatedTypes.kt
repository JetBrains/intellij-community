// "Use 'contextOf<SubFoo>()' as receiver" "true"
// COMPILER_ARGUMENTS: -Xcontext-parameters
// WITH_STDLIB
// API_VERSION: 2.2
// K2_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER

open class Foo {
    fun bar() {
    }
}
class SubFoo : Foo()

fun Foo.test() {
    context(_: Foo, _: SubFoo)
    fun local() {
        ba<caret>r()
    }
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddExplicitReceiverFix
