// PROBLEM: 'equals' should take 'Any?' as its argument
// FIX: none
// WITH_STDLIB
// K2_ERROR: RESERVED_MEMBER_INSIDE_VALUE_CLASS
// K2_ERROR: RESERVED_MEMBER_INSIDE_VALUE_CLASS
@JvmInline
value class B2(val a: IntArray) {
    fun <caret>equals(other: B2): Boolean = a.contentEquals(other.a)
    override fun hashCode(): Int = a.contentHashCode()
}
