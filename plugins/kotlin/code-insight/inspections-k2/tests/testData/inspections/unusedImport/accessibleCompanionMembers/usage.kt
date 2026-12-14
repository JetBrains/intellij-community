package main

import other.Base
import other.Base.create
import other.Base.create as factory

class Derived : Base() {
    fun use() = create() + factory()
}
