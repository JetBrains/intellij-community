fun <T> pair(first: T, second: T) {}

fun test() {
    val first = "a"
    val second = "b"
    pair(<caret>)
}

// EXIST: "first, second"
