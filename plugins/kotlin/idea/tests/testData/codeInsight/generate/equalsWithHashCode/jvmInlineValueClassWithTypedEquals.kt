// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses
@JvmInline
value class <caret>Money(val cents: Long) {
    override fun equals(other: Any?): Boolean {
        if (other !is Money) return false
        return equals(other)
    }

    fun equals(other: Money): Boolean = true

    override fun hashCode(): Int = 0
}