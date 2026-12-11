// SAFE_DELETE_OPTIONS: deleteHierarchy=false
interface Api {
    fun run(x: Int)
}

abstract class Impl : Api {
    override fun run(<caret>x: Int) {}
}
