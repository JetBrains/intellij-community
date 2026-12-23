fun <T> foo(p: T) {}
fun <T> foo(p: List<T>) {}

fun test() {
    val value1: String = ""
    val value2: List<String> = TODO()
    foo(value<caret>)
}

// ORDER: value2
// ORDER: value1
