// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// K2_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
// K2_AFTER_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
class D3 {
    companion {
        fun <caret>Int.foo(): Int = 42
    }
}

companion fun D3.foo(): Int = 7

fun use(): Int = D3.foo()
