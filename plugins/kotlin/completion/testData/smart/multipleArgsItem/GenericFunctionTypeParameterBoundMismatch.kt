fun <T : Number> consume(value: T, count: Int) {}

fun test(value: String, count: Int) {
    consume(<caret>)
}

// ABSENT: "value, count"
