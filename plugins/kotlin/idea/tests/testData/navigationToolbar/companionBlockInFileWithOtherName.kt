// NAV_BAR_ITEMS: src, companionBlockInFileWithOtherName.kt, Foo, companion, inCompanionBlock
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions

class Foo {
    companion object {
        fun inCompanionObject() {}
    }

    companion {
        val inCompanionBlock: String = "hello"

        fun inCompanionBlock() { <caret> }
    }

    val foo: String = "foo"
}
