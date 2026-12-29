fun <T : Any> consume(item: T) {}

fun test(text: String, nullableText: String?) {
    consume(<caret>)
}

// EXIST: text
// ABSENT: nullableText
