// PROBLEM: none

@RequiresOptIn
annotation class Marker

open class Foo @Marker constructor()

@<caret>OptIn(Marker::class)
class Bar : Foo {
    constructor() : super()
}
