class Test {
    @Ann(intValues = [LEFT.toLong(), RIGHT.toLong()])
    private val alignment = 0

    @Values(LEFT.toLong(), RIGHT.toLong())
    private val state = 0

    @Values(LEFT.toLong())
    private val single = 0

    companion object {
        private const val LEFT = 1
        private const val RIGHT = 2
    }
}