fun <T> consume(item: T) {}

fun <R> anything(): R = TODO()

fun test(text: String, nullableText: String?) {
    consume(<caret>)
}

// EXIST: text
// EXIST: nullableText
// ABSENT: anything
