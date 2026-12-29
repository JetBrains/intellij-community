fun <T> consume(item: T) {}
fun consume(item: Int) {}

fun test(aText: String, bNumber: Int) {
    consume(<caret>)
}

// WITH_ORDER
// EXIST: bNumber
// EXIST: aText
