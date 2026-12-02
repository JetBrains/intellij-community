fun String.toSha1() {
    val to<caret>Digest = this
    println(toDigest)
    with(42) {
        bar(toDigest.toByteArray())
    }
}

private fun Int.bar(bytes: ByteArray) {}
