class Box<T>

fun <T : Number> consume(box: Box<T>) {}

fun test(intBox: Box<Int>, stringBox: Box<String>) {
    consume(<caret>)
}

// EXIST: intBox
// ABSENT: stringBox
