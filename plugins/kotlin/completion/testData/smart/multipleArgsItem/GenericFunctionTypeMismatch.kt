fun <T> consume(handler: (Int) -> T, count: Int) {}

fun test(handler: (String) -> String, count: Int) {
    consume(<caret>)
}

// ABSENT: "handler, count"
