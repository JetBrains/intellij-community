// PRIORITY: LOW
fun test(obj: Any): String {
    return <caret>when (obj) {
        // why
        is String -> "string"
        else -> "unknown"
    }
}
