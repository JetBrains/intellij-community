// "Replace the receiver with 'Base'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
open class Base<T> {
    companion object {
        fun fromBase(): Int = 1
    }
}

open class Middle : Base<String>()

class Sub : Middle()

fun outside(sub: Sub) {
    sub.<caret>fromBase()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
