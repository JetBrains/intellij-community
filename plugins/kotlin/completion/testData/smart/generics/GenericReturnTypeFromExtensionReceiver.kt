class Box<T>

fun <T> Box<T>.sameBox(): Box<T> = this
fun <T, B : Box<T>> B.sameBoxFromBound(): Box<T> = this
fun <T, R> Box<T>.otherBox(): Box<R> = Box()

fun test(ints: Box<Int>): Box<String> {
    return ints.<caret>
}

// EXIST: otherBox
// ABSENT: sameBox
// ABSENT: sameBoxFromBound
