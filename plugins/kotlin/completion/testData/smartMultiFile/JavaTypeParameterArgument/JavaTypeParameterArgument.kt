fun test(text: String, number: Int) {
    JavaClass.consume(<caret>)
}

// EXIST: text
// EXIST: number
// EXIST: null
