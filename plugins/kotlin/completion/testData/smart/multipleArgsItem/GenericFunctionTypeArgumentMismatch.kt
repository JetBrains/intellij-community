fun <T> consume(items: Map<T, Int>, count: Int) {}

fun test(items: Map<String, String>, count: Int) {
    consume(<caret>)
}

// ABSENT: "items, count"
