// FIR_COMPARISON
// FIR_IDENTICAL
fun <T : CharSequence> consume(item: T) {}

fun test(valueA: Int, valueB: String) {
    consume(value<caret>)
}

// ORDER: valueB
// ORDER: valueA
