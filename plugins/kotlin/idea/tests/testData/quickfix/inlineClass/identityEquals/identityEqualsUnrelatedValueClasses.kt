// "Replace '===' with '=='" "false"
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS
// K2_AFTER_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class Foo(val x: Int)

@JvmInline
value class Bar(val y: String)

fun f(foo: Foo, bar: Bar) = foo <caret>=== bar
