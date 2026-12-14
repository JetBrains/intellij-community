// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
// PROBLEM: none
class Shelf {
    private class Item /* note */<caret>;

    companion {
        fun make(): Any = Item()
    }
}
