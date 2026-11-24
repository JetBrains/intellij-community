// EXTRACTABLE: true

fun target(a: Int, b: Int): Int = a + b

fun caller(x: Int, y: Int): Int {
    return <selection><caret>target(x, y)</selection>
}
