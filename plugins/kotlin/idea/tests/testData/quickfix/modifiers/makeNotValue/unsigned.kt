// "Remove 'value' modifier" "false"
// WITH_STDLIB
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS
// K2_AFTER_ERROR: FORBIDDEN_IDENTITY_EQUALS

fun f(a: UInt, b: UInt) = a <caret>=== b
