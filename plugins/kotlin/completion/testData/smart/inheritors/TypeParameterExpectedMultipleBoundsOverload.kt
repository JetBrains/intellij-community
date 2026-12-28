interface X
interface A : X
interface B

class OnlyA : A
class Both : A, B

fun <T> consume(item: T) where T : A, T : B {}
fun consume(item: X) {}

fun test() {
    consume(<caret>)
}

// EXIST: { itemText: "object : X{...}" }
// EXIST: { itemText: "object : A{...}" }
// EXIST: OnlyA
// EXIST: Both
// ABSENT: { itemText: "object : B{...}" }
