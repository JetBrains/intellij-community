fun foo(a: Int, b: Char) {}
fun foo(a: String) {}
fun foo(b: Char) {}

fun bar(pInt: Int, pString: String, pChar: Char) {
    foo(a = <caret>)
}

// EXIST: pInt
// EXIST: pString
// ABSENT: pChar
