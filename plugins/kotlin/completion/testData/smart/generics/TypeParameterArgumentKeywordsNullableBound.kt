fun <T : CharSequence?> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// EXIST: null
// ABSENT: true
// ABSENT: false
