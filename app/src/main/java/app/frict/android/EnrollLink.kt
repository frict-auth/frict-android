package app.frict.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The enrollment form's activation link. [opened] while it is the link this app was opened with: a browser sign-up
 * started that enrollment and waits for the person to come back to it.
 */
class EnrollLink {
    var text by mutableStateOf("")
        private set
    var opened = false
        private set

    fun open(link: String) {
        text = link
        opened = true
    }

    /** Typed, pasted or scanned. */
    fun enter(link: String) {
        text = link
        opened = false
    }

    fun clear() = enter("")
}
