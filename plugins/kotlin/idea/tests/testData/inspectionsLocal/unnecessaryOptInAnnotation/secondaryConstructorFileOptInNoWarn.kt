// PROBLEM: none

@file:<caret>OptIn(Marker::class)

@RequiresOptIn
annotation class Marker

open class Foo @Marker constructor()

class Bar : Foo {
    constructor() : super()
}
