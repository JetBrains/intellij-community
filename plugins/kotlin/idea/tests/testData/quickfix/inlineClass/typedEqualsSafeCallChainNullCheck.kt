// "Add 'equals(other: NullChain)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class NullChain(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is NullChain) return false
        if (other?.v == null) return false
        return v == other.v
    }

    override fun hashCode(): Int = v
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
