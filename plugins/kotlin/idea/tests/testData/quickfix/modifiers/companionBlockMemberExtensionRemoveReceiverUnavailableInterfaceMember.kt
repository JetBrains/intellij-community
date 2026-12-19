// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks
// K2_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
// K2_AFTER_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
interface Ticker {
    fun tick(x: String): Int = 1
}

class Clock : Ticker {
    companion {
        fun <caret>Int.tick(x: String): Int = 42
    }
}
