fun consume(items: List<String>, count: Int) {}

fun test(items: List<Int>, count: Int) {
    consume(<caret>)
}

// ABSENT: "items, count"
