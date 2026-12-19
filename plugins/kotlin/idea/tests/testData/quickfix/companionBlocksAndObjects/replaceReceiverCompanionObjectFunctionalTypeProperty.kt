// "Replace the receiver with 'Handlers'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
class Handlers {
    companion object {
        val handler: () -> Unit = {}
    }
}

fun calls(h: Handlers) {
    h.<caret>handler()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
