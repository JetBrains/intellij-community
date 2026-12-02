// PROBLEM: none

@RequiresOptIn
annotation class Marker

open class Foo {
    @Marker
    constructor(value: Int)
}

class Bar : Foo {
    @<caret>OptIn(Marker::class)
    constructor() : super(0)
}
