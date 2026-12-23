fun foo(vararg a: Int) {}
fun foo(a: String) {}

fun bar(pIntArray: IntArray, pString: String, pInt: Int) {
    foo(a = <caret>)
}

// EXIST: pIntArray
// EXIST: pString
// ABSENT: pInt
