// "Replace the receiver with 'Shape'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
interface Shape {
    companion object {
        fun create(): Shape = Square()
    }
}

class Square : Shape

fun outside(sq: Square) {
    sq.<caret>create()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
