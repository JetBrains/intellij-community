// "Surround with 'with(contextOf<Foo>()) { ... }'" "false"
// COMPILER_ARGUMENTS: -Xcontext-parameters
// WITH_STDLIB
// API_VERSION: 2.2
// K2_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER
// K2_AFTER_ERROR: RECEIVER_SHADOWED_BY_CONTEXT_PARAMETER

class Foo {
    fun String.bar() {
    }
}

fun Foo.test() {
    context(_: Foo, _: Foo)
    fun local() {
        "".ba<caret>r()
    }
}
