// PROBLEM: none

@RequiresOptIn
annotation class Marker

@Marker
fun value(): Int = 0

open class Foo(value: Int)

class Bar : Foo {
    @<caret>OptIn(Marker::class)
    constructor() : super(value())
}
