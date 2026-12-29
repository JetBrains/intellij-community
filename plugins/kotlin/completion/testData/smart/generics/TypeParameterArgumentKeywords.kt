fun <T> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// EXIST: null
// EXIST: true
// EXIST: false
