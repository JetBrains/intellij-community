interface I<T>

class C1<T> : I<T>
class C2 : I<String>

fun <T> foo(): I<T> {
    return <caret>
}

// EXIST: C1
// EXIST: { itemText: "object : I<T>{...}" }
// ABSENT: C2
