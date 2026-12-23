sealed class First {
    object MemberOfFirst : First()
}

sealed class Second {
    object MemberOfSecond : Second()
}

fun foo(first: First) {}
fun foo(second: Second) {}

fun test() {
    foo(<caret>)
}

// ORDER: First
// ORDER: Second
// ORDER: MemberOfFirst
// ORDER: MemberOfSecond
