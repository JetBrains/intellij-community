fun foo(p: Int) {}
fun <T> foo(p: List<T>) {}

fun bar(pList: List<String>, pInt: Int, pChar: Char) {
    foo(<caret>)
}

// EXIST: pList
// EXIST: pInt
// ABSENT: pChar
