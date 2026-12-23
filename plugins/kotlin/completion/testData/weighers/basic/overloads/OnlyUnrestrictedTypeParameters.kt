fun <T> foo(p: T, i: Int) {}
fun <T> foo(p: T, s: String) {}

fun test() {
    val throwable: String = ""
    foo(thro<caret>)
}

// ORDER: throwable
// ORDER: throw
