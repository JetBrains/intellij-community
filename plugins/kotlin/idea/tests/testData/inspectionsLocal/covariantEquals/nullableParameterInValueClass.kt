// PROBLEM: 'equals' should take 'Any?' as its argument
// FIX: none
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses
@JvmInline
value class B2(val a: IntArray) {
    fun <caret>equals(other: B2?): Boolean = a.contentEquals(other?.a)
    override fun hashCode(): Int = a.contentHashCode()
}
