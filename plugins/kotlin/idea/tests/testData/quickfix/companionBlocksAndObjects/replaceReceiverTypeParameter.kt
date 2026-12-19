// "Replace the receiver with 'Target'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
open class Target {
    companion {
        fun make(): Int = 1
    }
}

fun <T : Target> calls(t: T) {
    t.<caret>make()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
