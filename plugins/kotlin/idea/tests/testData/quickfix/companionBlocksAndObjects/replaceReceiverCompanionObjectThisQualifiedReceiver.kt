// "Replace the receiver with 'Pure'" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
class Pure {
    companion object {
        fun ping() {}
    }
}

class Holder {
    val p = Pure()

    fun calls() {
        this.p.<caret>ping()
    }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceInstanceReceiverWithClassNameFix
