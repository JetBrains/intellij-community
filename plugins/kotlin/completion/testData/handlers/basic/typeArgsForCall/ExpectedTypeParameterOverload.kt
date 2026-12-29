// FIR_COMPARISON
// FIR_IDENTICAL
fun <E> makeList(): List<E> = TODO()

fun <T> consume(item: T) {}
fun consume(item: Int) {}

fun test() {
    consume(<caret>)
}

// ELEMENT: makeList
