interface I<T>

class C1<T> : I<T> {
    fun foo(): I<String> {
        return <caret>
    }
}

class C2 : I<Int>

// EXIST: C1
// ABSENT: C2
