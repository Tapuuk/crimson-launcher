package com.phonelauncher.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * A text field's text held on screen, so letters typed faster than a ViewModel echoes them back are not dropped and the
 * cursor does not jump. A value from the owner replaces the text unless it is one of this field's own edits arriving late.
 */
class TypedText(initial: String) {
    var text by mutableStateOf(initial)
        private set
    private val sent = ArrayDeque<String>()

    fun type(value: String) {
        text = value
        sent.addLast(value)
        if (sent.size > MAX_IN_FLIGHT) sent.removeFirst()
    }

    fun sync(value: String) {
        val i = sent.indexOf(value)
        if (i >= 0) {
            repeat(i + 1) { sent.removeFirst() }
            return
        }
        sent.clear()
        text = value
    }

    private companion object {
        const val MAX_IN_FLIGHT = 64
    }
}

@Composable
fun rememberTypedText(owned: String): TypedText {
    val typed = remember { TypedText(owned) }
    LaunchedEffect(typed, owned) { typed.sync(owned) }
    return typed
}
