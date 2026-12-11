package test

annotation class Open

@Open
/*<# open #>*/class Annotated {
    /*<# open #>*/fun overridable() {}

    final fun fixed() {}
}

class Plain {
    fun member() {}
}
