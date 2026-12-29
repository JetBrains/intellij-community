class Box<T> {
    fun sameBox(): Box<T> = this
    fun <R> otherBox(): Box<R> = Box()
}

fun test(ints: Box<Int>): Box<String> {
    return ints.<caret>
}

// EXIST: otherBox
// ABSENT: sameBox
