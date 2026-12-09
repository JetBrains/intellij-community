// "Add 'inline' modifier" "false"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: UNSUPPORTED_FEATURE
// K2_AFTER_ERROR: UNSUPPORTED_FEATURE
// A class with two fields cannot be inline, so the compiler does not report the missing 'inline'
<caret>value class Point(val x: Int, val y: Int)
