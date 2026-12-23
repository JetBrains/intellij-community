open class B {
    constructor(p: Int)
    constructor(p: String)
}

class C : B {
    constructor(pInt: Int, pString: String, pChar: Char) : super(<caret>)
}

// EXIST: pInt
// EXIST: pString
// ABSENT: pChar

// IGNORE_K2
