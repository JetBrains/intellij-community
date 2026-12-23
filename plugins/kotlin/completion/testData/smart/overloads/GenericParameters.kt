fun <T> foo(p: List<T>) {}
fun <T> foo(p: Set<T>) {}

fun bar(pList: List<String>, pSet: Set<String>, pInt: Int) {
    foo(<caret>)
}

// EXIST: pList
// EXIST: pSet
// ABSENT: pInt
