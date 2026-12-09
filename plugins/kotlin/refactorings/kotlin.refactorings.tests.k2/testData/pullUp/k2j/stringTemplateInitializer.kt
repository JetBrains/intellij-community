class <caret>B: A() {
    // INFO: {"checked": "true"}
    val plain = "p"
    // INFO: {"checked": "true"}
    val withTemplate = "a${1 + 1}b"
    // INFO: {"checked": "true"}
    val rawText = """r"""
}