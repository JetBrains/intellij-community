interface Parent<out T>

class StringSub : Parent<String>
class IntSub : Parent<Int>

fun test(a: Parent<CharSequence>) {}

fun abc() {
    test(<caret>)
}

// EXIST: StringSub
// ABSENT: IntSub
