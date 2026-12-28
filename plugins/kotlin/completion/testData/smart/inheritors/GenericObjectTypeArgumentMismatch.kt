interface I<T>

object StringObject : I<String>
object IntObject : I<Int>

fun foo(i: I<Int>) {}

fun bar() {
    foo(<caret>)
}

// EXIST: IntObject
// ABSENT: StringObject
