// PROBLEM: none

@RequiresOptIn
annotation class Marker

open class Foo @Marker constructor()

class Bar : Foo {
    @<caret>OptIn(Marker::class)
    constructor() : super()
}
