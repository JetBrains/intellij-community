// "Add 'equals(other: WhenS)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class WhenS(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is WhenS) return false
        return when (val ov = other?.v) {
            null -> false
            else -> v % 10 == ov % 10
        }
    }

    override fun hashCode(): Int = v % 10
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
