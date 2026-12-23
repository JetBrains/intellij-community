open class B {
    constructor(p: Int)
    constructor(p: String)
}

class C(pInt: Int, pString: String, pChar: Char) : B(<caret>)

// EXIST: pInt
// EXIST: pString
// ABSENT: pChar

// IGNORE_K2
