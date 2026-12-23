fun foo(vararg p: Int) {}
fun foo(vararg p: String) {}
fun foo(p: Char) {}

fun bar(pIntArray: IntArray, pStringArray: Array<String>, pCharArray: CharArray, pString: String, pChar: Char) {
    foo(*<caret>)
}

// EXIST: pIntArray
// EXIST: pStringArray
// ABSENT: pCharArray
// ABSENT: pString
// ABSENT: pChar
