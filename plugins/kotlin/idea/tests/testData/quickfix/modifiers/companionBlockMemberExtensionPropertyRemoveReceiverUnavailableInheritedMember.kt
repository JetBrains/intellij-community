// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks
// K2_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
// K2_AFTER_ERROR: COMPANION_BLOCK_MEMBER_EXTENSION
interface Sized {
    val size: Int
}

abstract class Box : Sized {
    companion {
        val Int.<caret>size: Int get() = 42
    }
}
