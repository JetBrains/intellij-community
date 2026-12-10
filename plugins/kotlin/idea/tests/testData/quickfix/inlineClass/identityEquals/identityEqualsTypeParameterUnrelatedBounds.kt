// "Replace '===' with '=='" "false"
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS
// K2_AFTER_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class Name(val value: String) : Comparable<Name> {
    override fun compareTo(other: Name): Int = value.compareTo(other.value)
}

fun <T> f(t: T, n: Name) where T : CharSequence, T : Comparable<T> = t <caret>=== n
