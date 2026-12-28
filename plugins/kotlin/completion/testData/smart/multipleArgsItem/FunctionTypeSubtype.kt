fun consume(handler: (Int) -> CharSequence, email: String, password: String) {}

fun test(handler: (Number) -> String, email: String, password: String) {
    consume(<caret>)
}

// EXIST: "handler, email, password"
