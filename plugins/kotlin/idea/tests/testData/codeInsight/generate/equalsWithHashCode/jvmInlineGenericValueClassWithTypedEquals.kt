// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses
@JvmInline
value class <caret>Box<T>(val t: T) {
    override fun equals(other: Any?): Boolean {
        if (other !is Box<*>) return false
        return equals(other)
    }

    fun equals(other: Box<*>): Boolean = true

    override fun hashCode(): Int = 0
}