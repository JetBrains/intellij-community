// FIR_COMPARISON
// FIR_IDENTICAL
class Box<T>

fun boxA(): Box<String> = Box()
fun <T> boxB(): Box<T> = Box()
fun boxC(): Box<Int> = Box()

fun consume(value: Box<Int>) {}

fun test() {
    consume(box<caret>)
}

// ORDER: boxB
// ORDER: boxC
// ORDER: boxA
