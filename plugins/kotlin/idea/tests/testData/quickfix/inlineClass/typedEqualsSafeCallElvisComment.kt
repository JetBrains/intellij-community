// "Add 'equals(other: Cmt)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class Cmt(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is Cmt) return false
        val ov = other?.v /* keep */ ?: return false
        return v % 10 == ov % 10
    }

    override fun hashCode(): Int = v % 10
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
