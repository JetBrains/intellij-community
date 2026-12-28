fun <T> consume(items: List<T>, count: Int) {}

fun test(items: List<String>, count: Int) {
    consume(<caret>)
}

// EXIST: "items, count"
