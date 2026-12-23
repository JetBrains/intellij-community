class C<E> {
    fun foo(vararg p: E) {}
    fun foo(vararg p: Int) {}
}

fun bar(c: C<String>, pIntArray: IntArray, pStringArray: Array<String>, pCharArray: Array<Char>) {
    c.foo(*<caret>)
}

// EXIST: pIntArray
// EXIST: pStringArray
// ABSENT: pCharArray
