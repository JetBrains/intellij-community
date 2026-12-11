// "Add 'equals(other: WhenP)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class WhenP(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is WhenP) return false
        return when (other?.v) {
            null, 0 -> false
            else -> v == other.v
        }
    }

    override fun hashCode(): Int = v
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
