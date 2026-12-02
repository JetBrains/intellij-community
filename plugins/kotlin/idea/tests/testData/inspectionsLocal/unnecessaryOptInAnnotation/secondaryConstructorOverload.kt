@RequiresOptIn
annotation class Marker

open class Foo {
    constructor()

    @Marker
    constructor(value: Int)
}

class Bar : Foo {
    @<caret>OptIn(Marker::class)
    constructor() : super()
}
