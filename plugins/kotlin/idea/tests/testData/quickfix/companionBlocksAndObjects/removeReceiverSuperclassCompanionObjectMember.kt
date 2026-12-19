// "Remove the receiver" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: UNRESOLVED_REFERENCE
open class Base {
    companion object {
        fun fromBaseObj() {}
    }
}

class Sub : Base() {
    fun inSub(s: Sub) {
        s.<caret>fromBaseObj()
    }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.RemoveInstanceReceiverForCompanionMemberFix
