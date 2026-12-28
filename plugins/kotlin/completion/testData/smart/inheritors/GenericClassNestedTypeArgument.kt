interface I<T>

class C1<T> : I<List<T>>
class C2<T, R> : I<Map<T, R>>
class C3<T : Number> : I<List<T>>
class C4<T : CharSequence> : I<List<T>>

fun foo(i: I<List<Int>>) {}

fun bar() {
    foo(<caret>)
}

// EXIST: C1
// EXIST: C3
// ABSENT: C2
// ABSENT: C4
