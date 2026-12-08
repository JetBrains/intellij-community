// "Add 'equals(other: SafeCast)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class SafeCast(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean =
        (other as? SafeCast)?.v?.rem(10) == v % 10

    override fun hashCode(): Int = v % 10
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
