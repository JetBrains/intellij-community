// PROBLEM: none
class A {
    val x: Int = TODO()

    init {
        println(<caret>listOf(x).map { it + 1 })
    }
}
