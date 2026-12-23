fun foo(a: Int) {}
fun foo(a: String) {}

fun test() {
    val value1: Char = 'c'
    val value2: Int = 1
    val value3: Boolean = true
    val value4: String = ""
    foo(value<caret>)
}

// ORDER: value2
// ORDER: value4
// ORDER: value1
// ORDER: value3
