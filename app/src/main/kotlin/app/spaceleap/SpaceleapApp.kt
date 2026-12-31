package app.spaceleap

import android.app.Application
import android.content.Context

open class SpaceleapApp : Application() {
    val assistant by lazy(::create)
    protected open fun create() = Assistant(this)
}

val Context.assistant get() = (applicationContext as SpaceleapApp).assistant
