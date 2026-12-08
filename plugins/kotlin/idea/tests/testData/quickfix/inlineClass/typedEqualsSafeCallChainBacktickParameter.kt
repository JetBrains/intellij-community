// "Add 'equals(`other x`: Tick)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

@JvmInline
value class Tick(val v: Int) {
    override fun <caret>equals(`other x`: Any?): Boolean {
        if (`other x` !is Tick) return false
        return `other x`?.v?.rem(10) == v % 10
    }

    override fun hashCode(): Int = v % 10
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
