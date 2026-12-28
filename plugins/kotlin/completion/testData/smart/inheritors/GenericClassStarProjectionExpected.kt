interface I<T>

class C1<T> : I<T>
class C2 : I<String>
object O : I<Int>

fun foo(i: I<*>) {}

fun bar() {
    foo(<caret>)
}

// EXIST: C1
// EXIST: C2
// EXIST: O
