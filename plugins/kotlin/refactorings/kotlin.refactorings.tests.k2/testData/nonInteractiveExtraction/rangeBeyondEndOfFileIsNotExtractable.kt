// EXTRACTABLE: false
// END_OFFSET_SHIFT: 10

fun target(a: Int, b: Int): Int = a + b

fun caller(x: Int, y: Int): Int {
    return <caret>target(x, y)
<selection>}</selection>
