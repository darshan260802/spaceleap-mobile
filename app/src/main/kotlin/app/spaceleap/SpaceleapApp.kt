package app.spaceleap

import android.app.Application
import android.content.Context

class SpaceleapApp : Application() {
    val assistant by lazy { Assistant(this) }
}

val Context.assistant get() = (applicationContext as SpaceleapApp).assistant
