// "Replace the receiver with 'Odd Name'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
class `Odd Name` {
    companion object {
        fun ping() {}
    }
}

fun calls(o: `Odd Name`) {
    o.<caret>ping()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
