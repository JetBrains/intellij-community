// SAFE_DELETE_OPTIONS: deleteHierarchy=false
open class Base {
    open fun foo(<caret>x: Int) {}
}

abstract class Mid : Base() {
    abstract override fun foo(x: Int)
}

class Leaf : Mid() {
    override fun foo(x: Int) {}
}
