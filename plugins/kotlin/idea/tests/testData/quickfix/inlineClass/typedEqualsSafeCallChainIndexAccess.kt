// "Add 'equals(other: Indexed)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class Indexed(val list: List<Int>) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is Indexed) return false
        return other?.list?.get(0) == list[0]
    }

    override fun hashCode(): Int = list[0]
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
