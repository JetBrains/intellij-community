// "Configure arguments for the feature: explicit context arguments" "true"
// LANGUAGE_VERSION: 2.4
// APPLY_QUICKFIX: false
// K2_ERROR: NO_CONTEXT_ARGUMENT
// K2_ERROR: UNSUPPORTED_FEATURE
// K2_AFTER_ERROR: NO_CONTEXT_ARGUMENT
// K2_AFTER_ERROR: UNSUPPORTED_FEATURE

context(x: String)
fun foo(count: Int): String = x.repeat(count)

fun main() {
    foo(<caret>x = "foo", count = 2)
}

