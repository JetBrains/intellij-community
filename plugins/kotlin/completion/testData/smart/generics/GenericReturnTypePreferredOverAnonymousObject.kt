fun consume(list: List<String>) {}

fun test() {
    consume(<caret>)
}

// WITH_ORDER
// EXIST: listOf
// EXIST: { itemText: "object : List<String>{...}" }
