// PRIORITY: LOW
fun test(obj: Any) = <caret>when (obj) {
    // why
    is String -> "string"
    else -> "unknown"
}
