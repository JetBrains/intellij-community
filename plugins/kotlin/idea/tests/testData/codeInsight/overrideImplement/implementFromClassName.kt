interface Runnable {
    fun run()
}

class <caret>A : Runnable {
    fun foo() {
    }
}

// MEMBER: "run(): Unit"