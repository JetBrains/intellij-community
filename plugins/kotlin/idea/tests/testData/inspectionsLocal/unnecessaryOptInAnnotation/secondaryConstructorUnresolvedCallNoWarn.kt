// PROBLEM: none
// K2_ERROR: ARGUMENT_TYPE_MISMATCH

@RequiresOptIn
annotation class Marker

@Marker
fun marked() {}

open class Foo(value: Int)

class Bar : Foo {
    @<caret>OptIn(Marker::class)
    constructor() : super("invalid") {
        marked()
    }
}
