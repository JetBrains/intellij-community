internal class Outer {
    fun f(): Int {
        class Local {
            internal val x: Int = 1
        }
        return Local().x
    }
}
