// SAFE_DELETE_OPTIONS: deleteHierarchy=false
class C1Cmp : Comparator<String> {
    override fun compare(a: String, <caret>b: String): Int = a.length
}
