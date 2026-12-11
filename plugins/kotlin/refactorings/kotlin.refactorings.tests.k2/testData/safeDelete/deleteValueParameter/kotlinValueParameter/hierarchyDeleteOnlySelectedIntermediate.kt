// SAFE_DELETE_OPTIONS: deleteHierarchy=false
open class Base {
    open fun foo(x: Int) {}
}

open class Mid : Base() {
    override fun foo(<caret>x: Int) {}
}

class Leaf : Mid() {
    override fun foo(x: Int) {}
}
