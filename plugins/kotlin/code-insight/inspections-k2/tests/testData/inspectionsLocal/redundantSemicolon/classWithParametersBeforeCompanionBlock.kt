// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
class Shelf {
    private class Item(val i: Int)<caret>;

    companion {
        fun make(): Any = Item(1)
    }
}