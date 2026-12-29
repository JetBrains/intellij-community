class Box<T>

fun <E> anyBox(): Box<E> = Box()

fun <T> test(enclosing: Box<T>): Box<String> {
    return <caret>
}

// EXIST: anyBox
// ABSENT: enclosing
