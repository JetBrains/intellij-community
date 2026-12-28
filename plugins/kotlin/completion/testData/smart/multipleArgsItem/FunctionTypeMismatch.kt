fun consume(handler: (Int) -> String, email: String, password: String) {}

fun test(email: String, password: String) {
    val handler: (String) -> String = { it }
    consume(<caret>)
}

// ABSENT: "handler, email, password"
