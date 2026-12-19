// "Replace the receiver with 'Color'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
enum class Color {
    RED;

    companion object {
        fun parse(s: String): Color = RED
    }
}

fun calls() {
    Color.RED.<caret>parse("x")
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
