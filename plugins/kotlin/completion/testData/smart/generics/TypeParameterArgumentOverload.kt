fun <T : CharSequence> consume(item: T) {}
fun consume(item: Int) {}

fun test(text: String, number: Int, flag: Boolean) {
    consume(<caret>)
}

// EXIST: text
// EXIST: number
// ABSENT: flag
