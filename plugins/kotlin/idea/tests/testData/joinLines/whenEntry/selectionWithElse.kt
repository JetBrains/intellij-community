fun foo(x: Int, list: List<Int>) {
    val y = when (x) {
        <selection>1 -> "1"
        2 -> "2"
        in list -> "listed"
        is Number -> "Unknown"
        else -> "NaN"</selection>
    }
}
