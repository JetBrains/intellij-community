// EXTRACTABLE: false

fun target(a: Int, b: Int): Int = a + b

<selection>fun caller</selection>(x: Int, y: Int): Int {
    return <caret>target(x, y)
}
