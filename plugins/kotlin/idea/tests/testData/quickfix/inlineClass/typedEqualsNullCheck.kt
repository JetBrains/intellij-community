// "Add 'equals(other: NullCheck)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class NullCheck(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other == null) return false
        if (null === other) return false
        if (other !is NullCheck) return false
        return v == other.v
    }

    override fun hashCode(): Int = v
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
