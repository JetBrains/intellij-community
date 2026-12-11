// SAFE_DELETE_OPTIONS: deleteHierarchy=false
interface Api {
    fun run(x: Int)
}

open class Base : Api {
    override fun run(x: Int) {}
}

class Impl : Base() {
    override fun run(<caret>x: Int) {}
}
