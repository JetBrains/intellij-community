@RequiresOptIn
annotation class Marker

@RequiresOptIn
annotation class UnusedMarker

open class Foo @Marker constructor()

class Bar : Foo {
    @OptIn(Marker::class, <caret>UnusedMarker::class)
    constructor() : super()
}
