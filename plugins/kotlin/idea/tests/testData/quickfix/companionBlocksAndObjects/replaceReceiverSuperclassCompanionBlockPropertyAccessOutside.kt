// "Replace the receiver with 'Base'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
open class Base {
    companion {
        val count: Int = 1
    }
}

class Sub : Base()

fun outside(sub: Sub): Int = sub.<caret>count
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
