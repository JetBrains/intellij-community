// IS_APPLICABLE: false
interface LocalCompare {
    fun compareTo(other: String): Int
}

class Bridge : Comparable<String>, LocalCompare {
    override fun compareTo(<caret>other: String): Int = 0
}
