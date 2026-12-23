class A private constructor() {
    companion object {
        val firstA: A = A()
        val unrelatedA: Char = 'a'
    }
}

class B private constructor() {
    companion object {
        val firstB: B = B()
        val unrelatedB: Char = 'b'
    }
}

fun foo(p: A) {}
fun foo(p: B) {}

fun bar() {
    foo(<caret>)
}

// EXIST: firstA
// EXIST: firstB
// ABSENT: unrelatedA
// ABSENT: unrelatedB
