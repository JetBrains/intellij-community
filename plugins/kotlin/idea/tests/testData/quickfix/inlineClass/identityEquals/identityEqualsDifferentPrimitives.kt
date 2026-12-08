// "Replace '===' with '=='" "false"
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS
// K2_AFTER_ERROR: FORBIDDEN_IDENTITY_EQUALS

fun f(z: Boolean, b: Byte) = z <caret>=== b
