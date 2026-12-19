// "Replace the receiver with 'Shape'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
interface Shape {
    companion object {
        fun create(): Int = 1
    }
}

class Square : Shape {
    fun m(s: Square) {
        s.<caret>create()
    }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
