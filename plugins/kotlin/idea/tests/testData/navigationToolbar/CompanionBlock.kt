// NAV_BAR_ITEMS: src, CompanionBlock, companion, inCompanionBlock
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions

class CompanionBlock {
    companion object {
        fun inCompanionObject() {}
    }

    companion {
        val inCompanionBlock: String = "hello"

        fun inCompanionBlock() { <caret> }
    }
}
