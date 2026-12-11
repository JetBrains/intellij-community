interface Api {
    fun run(x: Int)
}

open class Base : Api {
    override fun run(x: Int) {}
}

class Impl : Base() {
    override fun r<caret>un(x: Int) {}
}
