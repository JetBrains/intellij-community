// "Use 'this' as receiver" "true"
// COMPILER_ARGUMENTS: -Xcontext-parameters
// WITH_STDLIB
// API_VERSION: 2.2
// K2_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER

class Foo(val id: String) {
    fun bar(): String = "member:$id"
}
typealias FooAlias = Foo

context(_: Foo, _: FooAlias)
fun Foo.b3() {
    ba<caret>r()
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddExplicitReceiverFix
