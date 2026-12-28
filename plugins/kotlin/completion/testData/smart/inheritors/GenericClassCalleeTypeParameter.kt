interface X
interface Y : X
interface Z

interface I<T>

class C1<T> : I<T>
class C2 : I<Y>
class C3 : I<Z>
class C4<T : Z> : I<T>

fun <T : X> foo(i: I<T>) {}

fun bar() {
    foo(<caret>)
}

// EXIST: C1
// EXIST: C2
// ABSENT: C3
