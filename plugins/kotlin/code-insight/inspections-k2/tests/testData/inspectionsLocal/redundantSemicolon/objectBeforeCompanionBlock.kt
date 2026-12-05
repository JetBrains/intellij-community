// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
// PROBLEM: none
class Shelf {
    private object Token<caret>;

    companion {
        fun make(): Any = Token
    }
}