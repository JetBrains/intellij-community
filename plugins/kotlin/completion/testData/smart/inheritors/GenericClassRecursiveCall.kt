interface I<T>

class C1<T> : I<T>
class C2 : I<String>

fun <T> foo(i: I<T>) {
    foo(<caret>)
}

// EXIST: C1
// EXIST: C2
