// "Replace '===' with '=='" "false"
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS
// K2_AFTER_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class Holder(val value: String)

fun <T : CharSequence> f(t: T, h: Holder) = t <caret>=== h
