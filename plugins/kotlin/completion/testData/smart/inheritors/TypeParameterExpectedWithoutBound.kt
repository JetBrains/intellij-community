class Other

fun <T> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// ABSENT: Any
// ABSENT: Other
// ABSENT: { itemText: "object : Any(){...}" }
