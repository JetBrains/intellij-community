// "Add 'equals(other: SafeCall)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class SafeCall(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean =
        other != null && other is SafeCall && other?.v == v

    override fun hashCode(): Int = v
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
