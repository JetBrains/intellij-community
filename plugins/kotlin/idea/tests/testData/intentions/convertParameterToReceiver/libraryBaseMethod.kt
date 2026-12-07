// IS_APPLICABLE: false
class Version(val n: Int) : Comparable<Version> {
    override fun compareTo(<caret>other: Version): Int = n - other.n
}
