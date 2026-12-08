// "Add 'equals(other: Chain)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class Chain(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is Chain) return false
        return (v % 10).toString() == other?.v?.rem(10)?.toString()
    }

    override fun hashCode(): Int = v % 10
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
