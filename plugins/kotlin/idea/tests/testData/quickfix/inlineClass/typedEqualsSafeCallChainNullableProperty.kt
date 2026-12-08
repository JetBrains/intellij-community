// "Add 'equals(other: Name)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class Name(val s: String?) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is Name) return false
        return other?.s?.length == s?.length
    }

    override fun hashCode(): Int = s?.length ?: 0
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
