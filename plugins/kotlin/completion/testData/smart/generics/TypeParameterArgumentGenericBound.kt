fun <T : List<String>> consume(item: T) {}

fun <E> anyList(): List<E> = TODO()
fun <E : Number> numberList(): List<E> = TODO()
fun <R> anything(): R = TODO()

fun test(strings: List<String>, ints: List<Int>) {
    consume(<caret>)
}

// EXIST: strings
// EXIST: anyList
// ABSENT: ints
// ABSENT: numberList
// ABSENT: anything
