// PROBLEM: none
class A {
    val x: Int = TODO()

    init {
        println(listOf(x).map <caret>{ it + 1 })
    }
}
