package com.leaf.lemonade.engine

import android.view.KeyEvent

object KeyMap {
    private val digits = arrayOf("Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine")

    fun robloxName(code: Int): String? {
        if (code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) return ('A' + (code - KeyEvent.KEYCODE_A)).toString()
        if (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) return digits[code - KeyEvent.KEYCODE_0]
        if (code in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) return "F" + (code - KeyEvent.KEYCODE_F1 + 1)
        return when (code) {
            KeyEvent.KEYCODE_SPACE -> "Space"
            KeyEvent.KEYCODE_ENTER -> "Return"
            KeyEvent.KEYCODE_TAB -> "Tab"
            KeyEvent.KEYCODE_DEL -> "Backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
            KeyEvent.KEYCODE_ESCAPE -> "Escape"
            KeyEvent.KEYCODE_SHIFT_LEFT -> "LeftShift"
            KeyEvent.KEYCODE_SHIFT_RIGHT -> "RightShift"
            KeyEvent.KEYCODE_CTRL_LEFT -> "LeftControl"
            KeyEvent.KEYCODE_CTRL_RIGHT -> "RightControl"
            KeyEvent.KEYCODE_ALT_LEFT -> "LeftAlt"
            KeyEvent.KEYCODE_ALT_RIGHT -> "RightAlt"
            KeyEvent.KEYCODE_DPAD_UP -> "Up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "Down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "Left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"
            KeyEvent.KEYCODE_COMMA -> "Comma"
            KeyEvent.KEYCODE_PERIOD -> "Period"
            KeyEvent.KEYCODE_SLASH -> "Slash"
            KeyEvent.KEYCODE_SEMICOLON -> "Semicolon"
            KeyEvent.KEYCODE_APOSTROPHE -> "Quote"
            KeyEvent.KEYCODE_LEFT_BRACKET -> "LeftBracket"
            KeyEvent.KEYCODE_RIGHT_BRACKET -> "RightBracket"
            KeyEvent.KEYCODE_BACKSLASH -> "BackSlash"
            KeyEvent.KEYCODE_MINUS -> "Minus"
            KeyEvent.KEYCODE_EQUALS -> "Equals"
            KeyEvent.KEYCODE_GRAVE -> "Backquote"
            KeyEvent.KEYCODE_PAGE_UP -> "PageUp"
            KeyEvent.KEYCODE_PAGE_DOWN -> "PageDown"
            KeyEvent.KEYCODE_MOVE_HOME -> "Home"
            KeyEvent.KEYCODE_MOVE_END -> "End"
            else -> null
        }
    }
}
