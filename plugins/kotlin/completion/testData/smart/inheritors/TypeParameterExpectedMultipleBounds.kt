interface A
interface B

class OnlyA : A
class OnlyB : B
class Both : A, B

fun <T> consume(item: T) where T : A, T : B {}

fun test() {
    consume(<caret>)
}

// EXIST: Both
// ABSENT: OnlyA
// ABSENT: OnlyB
// ABSENT: { itemText: "object : A{...}" }
// ABSENT: { itemText: "object : B{...}" }
