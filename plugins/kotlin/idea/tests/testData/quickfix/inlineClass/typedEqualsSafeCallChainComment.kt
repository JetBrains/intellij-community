// "Add 'equals(other: Comment)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class Comment(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is Comment) return false
        return other?.v /* c1 */?.rem(10) /* c2 */ == v % 10
    }

    override fun hashCode(): Int = v % 10
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
