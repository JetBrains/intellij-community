open class Test(val name: String) {
    private var myState = 0

    val isEmpty: Boolean
        get() = name.isEmpty()

    private var state: Int
        get() = myState
        private set(state) {
            if (myState == state) return
            myState = state
            println(state)
        }

    private inner class Inner {
        fun update() {
            if (this@Test.state != 0 && !this@Test.isEmpty) {
                this@Test.state = 0
            }
            println(this@Test.name)
        }
    }

    fun createCallback(): Callback {
        return object : Callback() {
            override fun call() {
                if (!this@Test.isEmpty) {
                    this@Test.state = this@Test.name.length
                }
            }
        }
    }

    abstract class Callback {
        abstract fun call()
    }

    companion object {
        fun createNamed(): Test {
            return object : Test("named") {
                override fun toString(): String {
                    return this.name
                }
            }
        }
    }
}
