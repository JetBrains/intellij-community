enum class Color { RED }
enum class Size { SMALL }
enum class Shape { ROUND }

fun foo(p: Color) {}
fun foo(p: Size?) {}

fun bar() {
    foo(<caret>)
}

// EXIST: { lookupString: "RED", itemText: "Color.RED" }
// EXIST: { lookupString: "SMALL", itemText: "Size.SMALL" }
// EXIST: null
// ABSENT: ROUND
