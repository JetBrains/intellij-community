fun <T> consume(items: MutableList<List<T>>, count: Int) {}

fun test(items: MutableList<List<String>>, count: Int) {
    consume(<caret>)
}

// EXIST: "items, count"
