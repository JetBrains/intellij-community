class C {
    constructor(p: Int)
    constructor(p: String)
    constructor(pInt: Int, pString: String, pChar: Char) : this(<caret>)
}

// EXIST: pInt
// EXIST: pString
// ABSENT: pChar

// IGNORE_K2
