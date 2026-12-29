fun <T : CharSequence> consume(item: T) {}

fun test(text: String, nullableText: String?, number: Int) {
    consume(<caret>)
}

// EXIST: text
// ABSENT: nullableText
// ABSENT: number
