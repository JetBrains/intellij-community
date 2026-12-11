// SAFE_DELETE_OPTIONS: deleteHierarchy=false
interface Api {
    fun run(x: Int)
}

class Impl : Api {
    override fun run(<caret>x: Int) {}
}
