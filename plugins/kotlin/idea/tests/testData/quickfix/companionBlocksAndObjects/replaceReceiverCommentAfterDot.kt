// "Replace the receiver with 'Example'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
class Example {
    companion {
        fun build(block: () -> Unit): Int = 1
    }
}

fun m(e: Example) {
    e. /* keep me */ bu<caret>ild {}
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
