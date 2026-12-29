class Box<T>

fun <T> anyBox(): Box<T> = Box()
fun <T : CharSequence> charSequenceBox(): Box<T> = Box()
fun <T : Number> numberBox(): Box<T> = Box()
fun <T> nestedBox(): Box<List<T>> = Box()
fun <T> nullableBox(): Box<T>? = null
fun <T> anything(): T = TODO()

fun consume(box: Box<String>) {}

fun test() {
    consume(<caret>)
}

// EXIST: anyBox
// EXIST: charSequenceBox
// ABSENT: numberBox
// ABSENT: nestedBox
// ABSENT: nullableBox
// ABSENT: anything
