internal class Stage {
    fun context(acceptor: Acceptor) {
        acceptor.acceptFace(object : Face {
            override fun subject(p: String?) {
                println(p)
            }
        })
        acceptor.setFace(object : Face {
            override fun subject(p: String?) {
                println(p)
            }
        })
    }

    fun lambdas(acceptor: Acceptor) {
        acceptor.acceptFace({ p: String? -> println(p) })
        acceptor.acceptFaces({ p: String? -> println(p) }, { p: String? -> println(p) })
        acceptor.acceptPrefixed("prefix", { p: String? -> println(p) })
        acceptor.acceptObject(Face { p: String? -> println(p) })
        acceptor.select(IntFace { p: String? -> 1 })
    }
}
