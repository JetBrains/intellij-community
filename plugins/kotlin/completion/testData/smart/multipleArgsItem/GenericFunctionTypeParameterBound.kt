fun <T : Number> consume(value: T, count: Int) {}

fun test(value: Double, count: Int) {
    consume(<caret>)
}

// EXIST: "value, count"
