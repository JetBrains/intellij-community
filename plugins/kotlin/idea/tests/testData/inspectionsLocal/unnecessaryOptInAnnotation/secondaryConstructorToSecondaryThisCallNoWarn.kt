// PROBLEM: none

@RequiresOptIn
annotation class Marker

class Foo {
    @Marker
    constructor(value: Int)

    @<caret>OptIn(Marker::class)
    constructor() : this(0)
}
