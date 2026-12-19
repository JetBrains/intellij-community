// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks
// K2_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
// K2_AFTER_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
class Example {
    fun foo(): Int = 1

    companion {
        fun <caret>Int.foo(): Int = 42
    }
}
