class Box<T>(value: T, count: Int)

fun test(value: String, count: Int) {
    Box(<caret>)
}

// EXIST: "value, count"
