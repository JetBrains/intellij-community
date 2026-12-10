// "Configure arguments for the feature: explicit context arguments" "false"
// LANGUAGE_VERSION: 2.3
// APPLY_QUICKFIX: false
// K2_ERROR: UNSUPPORTED_CONTEXTUAL_DECLARATION_CALL
// K2_ERROR: UNSUPPORTED_FEATURE
// K2_ERROR: UNSUPPORTED_FEATURE
// K2_AFTER_ERROR: UNSUPPORTED_CONTEXTUAL_DECLARATION_CALL
// K2_AFTER_ERROR: UNSUPPORTED_FEATURE
// K2_AFTER_ERROR: UNSUPPORTED_FEATURE

context(x: String)
fun foo(count: Int): String = x.repeat(count)

fun main() {
    foo(<caret>x = "foo", count = 2)
}

