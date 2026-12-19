// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks
// K2_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
// K2_AFTER_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
open class Base {
    fun tick(): Int = 1
}

class Clock : Base() {
    companion {
        fun <caret>Int.tick(): Int = 42
    }
}
