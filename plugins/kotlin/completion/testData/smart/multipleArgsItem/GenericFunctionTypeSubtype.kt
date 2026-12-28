fun <T> consume(handler: (Int) -> T, count: Int) {}

fun test(handler: (Number) -> String, count: Int) {
    consume(<caret>)
}

// EXIST: "handler, count"
