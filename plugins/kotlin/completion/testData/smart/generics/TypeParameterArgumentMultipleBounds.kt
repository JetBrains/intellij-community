interface A
interface B
interface Both : A, B

fun <T> consume(item: T) where T : A, T : B {}

fun test(a: A, b: B, both: Both) {
    consume(<caret>)
}

// EXIST: both
// ABSENT: a
// ABSENT: b
