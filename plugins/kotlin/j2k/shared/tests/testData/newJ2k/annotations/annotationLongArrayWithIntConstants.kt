internal annotation class Ann(val intValues: LongArray = [])

internal class J {
    fun foo() {
        @Ann(intValues = [1, 2]) var x: Int

        @Ann(intValues = [LEFT.toLong(), RIGHT.toLong()]) var y: Int
    }

    companion object {
        private const val LEFT = 1
        private const val RIGHT = 2
    }
}