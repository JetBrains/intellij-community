// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks
// K2_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
// K2_AFTER_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
class Clock {
    fun tick(): Int = 1
    fun m(): Int = 1.tick()
    companion {
        fun <caret>Int.tick(): Int = 42
    }
}
