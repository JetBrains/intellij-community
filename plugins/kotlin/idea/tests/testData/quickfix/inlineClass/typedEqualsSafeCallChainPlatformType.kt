// "Add 'equals(other: Plat)' and call it from 'equals(Any?)'" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+CustomEqualsInValueClasses

import java.io.File

@JvmInline
value class Plat(val f: File) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other !is Plat) return false
        val p = other?.f?.parent ?: return false
        return f.parent == p
    }

    override fun hashCode(): Int = 0
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypedEqualsFixFactory$AddTypedEqualsFix
