// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
// PROBLEM: none
class Shelf {
    private class Item<caret>;

    companion {
        fun make(): Any = Item()
    }
}