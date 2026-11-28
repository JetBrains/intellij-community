// "Use 'contextOf<Foo>()' as receiver" "false"
// COMPILER_ARGUMENTS: -Xcontext-parameters
// WITH_STDLIB
// API_VERSION: 2.2
// K2_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER
// K2_AFTER_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER

class Foo {
    fun bar() {
    }
}
typealias FooAlias = Foo

context(_: Foo, _: FooAlias)
fun Foo.test() {
    val ref = ::ba<caret>r
}
