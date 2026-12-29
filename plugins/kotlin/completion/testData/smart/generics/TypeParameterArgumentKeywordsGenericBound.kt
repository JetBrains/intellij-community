fun <T : Comparable<T>> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// EXIST: true
// EXIST: false
// ABSENT: null
