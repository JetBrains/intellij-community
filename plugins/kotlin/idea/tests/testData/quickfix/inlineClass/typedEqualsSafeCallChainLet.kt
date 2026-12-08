// "Add 'equals(other: Scoped)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class Scoped(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is Scoped) return false
        return other?.v?.let { it % 10 } == v % 10
    }

    override fun hashCode(): Int = v % 10
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
