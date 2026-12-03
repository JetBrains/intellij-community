internal class A {
    fun readOnly() {
        val list = listOf("a")
        val set = setOf("a")
        val empty = emptyList<String?>()
        val asList = listOf("a", "b")
    }

    fun changed() {
        val list = mutableListOf("a", "b")
        list.set(0, "c")
    }

    fun notStored(): Int {
        return mutableListOf<String>("a").size
    }
}
