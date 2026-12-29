fun <T : CharSequence> consume(item: T) {}

fun <E : CharSequence, F> test(text: E, unrelated: F) {
    consume(<caret>)
}

// EXIST: text
// ABSENT: unrelated
