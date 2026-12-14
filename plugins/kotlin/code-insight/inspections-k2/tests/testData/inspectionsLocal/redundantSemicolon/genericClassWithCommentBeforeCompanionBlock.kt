// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions
// PROBLEM: none
class Shelf {
    private class Item<T> /* first */ /* second */<caret>;

    companion {
        fun make(): Any = Item<Int>()
    }
}
