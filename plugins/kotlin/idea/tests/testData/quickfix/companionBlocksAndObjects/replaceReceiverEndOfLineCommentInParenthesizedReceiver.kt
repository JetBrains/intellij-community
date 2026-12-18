// "Replace the receiver with 'Fmt'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
class Fmt {
    companion {
        fun plain(): Int = 2
    }
}

fun b4(e: Fmt) {
    (e // in
    ).<caret>plain()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
