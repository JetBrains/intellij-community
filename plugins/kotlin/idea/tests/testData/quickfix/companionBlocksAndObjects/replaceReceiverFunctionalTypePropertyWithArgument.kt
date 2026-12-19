// "Replace the receiver with 'Handlers'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
class Handlers {
    companion {
        val handler: (Int) -> Int = { it }
    }
}

fun calls(h: Handlers) {
    h.<caret>handler(1)
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
