// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks
// K2_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
// K2_AFTER_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
class A5 {
    fun m() = 1.gen()
    companion {
        fun <T> <caret>T.gen(): List<T> = emptyList()
    }
}
