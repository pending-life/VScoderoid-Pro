package com.vscoderoid.pro

import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import org.json.JSONObject

/** Sticky Ctrl/Alt/Shift state shared by the on-screen key bar and the soft keyboard. */
class Mods {
    @Volatile var bits = 0
    fun has(m: Int) = (bits and m) != 0
    fun toggle(m: Int) { bits = bits xor m }
    fun consume(): Int { val b = bits; bits = 0; return b }
}

/** WebView that can inject real key events (with modifiers) into the one VS Code workbench. No JS bridge is used. */
class IdeWebView(ctx: Context) : WebView(ctx) {
    val mods = Mods()
    var onModsChanged: () -> Unit = {}
    private fun full(bits: Int): Int {
        var m = bits
        if (bits and KeyEvent.META_CTRL_ON != 0) m = m or KeyEvent.META_CTRL_LEFT_ON
        if (bits and KeyEvent.META_ALT_ON != 0) m = m or KeyEvent.META_ALT_LEFT_ON
        if (bits and KeyEvent.META_SHIFT_ON != 0) m = m or KeyEvent.META_SHIFT_LEFT_ON
        return m
    }

    /** Linux (evdev) scan codes. Without them the page sees an empty KeyboardEvent.code and VS Code shortcuts do not match. */
    private val scan: Map<Int, Int> = HashMap<Int, Int>().apply {
        fun row(first: Int, vararg codes: Int) { codes.forEachIndexed { i, c -> put(c, first + i) } }
        row(1, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_4,
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_0,
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_Q, KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_Y,
            KeyEvent.KEYCODE_U, KeyEvent.KEYCODE_I, KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_LEFT_BRACKET,
            KeyEvent.KEYCODE_RIGHT_BRACKET, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_G, KeyEvent.KEYCODE_H,
            KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_L, KeyEvent.KEYCODE_SEMICOLON, KeyEvent.KEYCODE_APOSTROPHE,
            KeyEvent.KEYCODE_GRAVE, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_BACKSLASH,
            KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_N,
            KeyEvent.KEYCODE_M, KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_SLASH)
        put(KeyEvent.KEYCODE_ALT_LEFT, 56); put(KeyEvent.KEYCODE_SPACE, 57)
        row(59, KeyEvent.KEYCODE_F1, KeyEvent.KEYCODE_F2, KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_F4, KeyEvent.KEYCODE_F5,
            KeyEvent.KEYCODE_F6, KeyEvent.KEYCODE_F7, KeyEvent.KEYCODE_F8, KeyEvent.KEYCODE_F9, KeyEvent.KEYCODE_F10)
        put(KeyEvent.KEYCODE_F11, 87); put(KeyEvent.KEYCODE_F12, 88)
        row(102, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_INSERT, KeyEvent.KEYCODE_FORWARD_DEL)
    }

    private fun send(action: Int, code: Int, meta: Int, down: Long) {
        dispatchKeyEvent(KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, meta,
            KeyCharacterMap.VIRTUAL_KEYBOARD, scan[code] ?: 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD))
    }

    /** Sends one shortcut like a hardware keyboard: modifiers down, key down/up, modifiers up. */
    fun chord(code: Int, mask: Int) {
        val t = SystemClock.uptimeMillis()
        val held = listOf(
            KeyEvent.META_CTRL_ON to KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.META_ALT_ON to KeyEvent.KEYCODE_ALT_LEFT,
            KeyEvent.META_SHIFT_ON to KeyEvent.KEYCODE_SHIFT_LEFT
        ).filter { mask and it.first != 0 }
        var bits = 0
        for ((m, k) in held) { bits = bits or m; send(KeyEvent.ACTION_DOWN, k, full(bits), t) }
        send(KeyEvent.ACTION_DOWN, code, full(mask), t)
        send(KeyEvent.ACTION_UP, code, full(mask), t)
        for ((m, k) in held.reversed()) { bits = bits and m.inv(); send(KeyEvent.ACTION_UP, k, full(bits), t) }
    }

    private fun takeMods(): Int { val m = mods.consume(); onModsChanged(); if (m != 0) restartKeyboard(); return m }

    /** The soft keyboard is re-created so it sends plain letters (no word suggestions) while Ctrl/Alt/Shift is on. */
    fun restartKeyboard() {
        val imm = context.getSystemService(InputMethodManager::class.java)
        val wasOpen = rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        imm.restartInput(this)
        // restartInput can make some keyboards close; if it was open it is shown again, so a pending chord (Ctrl+K ...) is not interrupted
        if (wasOpen) postDelayed({ if (hasFocus()) imm.showSoftInput(this, 0) }, 60)
    }

    fun press(code: Int) {
        val m = takeMods()
        // terminal paste: the page may not read the Android clipboard, so the app hands the text over itself
        if (code == KeyEvent.KEYCODE_V && m == (KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)) pasteShortcut()
        else chord(code, m)
    }

    /**
     * Ctrl+Shift+V: the same, proven path as the key bar's Paste button (Android clipboard handed to the focused editor/terminal).
     * It is posted out of the keyboard callback and never sent on as a raw key, which crashed the app.
     */
    private fun pasteShortcut() { post { try { paste() } catch (e: Exception) { /* a clipboard problem must never close the app */ } } }

    fun ifTerminal(yes: () -> Unit, no: () -> Unit) {
        evaluateJavascript("!!(document.activeElement&&document.activeElement.classList.contains('xterm-helper-textarea'))") {
            if (it == "true") yes() else no()
        }
    }

    /** Pastes the Android clipboard into whatever has focus: editor, terminal or a text box. */
    fun paste() {
        val text = try {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
            if (clip.itemCount == 0) return
            clip.getItemAt(0).coerceToText(context)?.toString() ?: return
        } catch (e: Exception) { return }            // clipboard owned by another app / not readable
        if (text.isEmpty()) return
        evaluateJavascript("(function(t){var e=document.activeElement;if(!e)return;var d=new DataTransfer();d.setData('text/plain',t);" +
            "if(e.dispatchEvent(new ClipboardEvent('paste',{clipboardData:d,bubbles:true,cancelable:true})))" +
            "document.execCommand('insertText',false,t);})(" + JSONObject.quote(text) + ")", null)
    }

    /** US layout: character -> key code and whether Shift is needed. */
    private fun keyFor(c: Char): Pair<Int, Boolean>? {
        if (c in 'a'..'z') return (KeyEvent.KEYCODE_A + (c - 'a')) to false
        if (c in 'A'..'Z') return (KeyEvent.KEYCODE_A + (c - 'A')) to true
        if (c in '0'..'9') return (KeyEvent.KEYCODE_0 + (c - '0')) to false
        if (c == ' ') return KeyEvent.KEYCODE_SPACE to false
        if (c == '\n') return KeyEvent.KEYCODE_ENTER to false
        val shiftedDigit = ")!@#$%^&*(".indexOf(c)
        if (shiftedDigit >= 0) return (KeyEvent.KEYCODE_0 + shiftedDigit) to true
        val keys = intArrayOf(KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_LEFT_BRACKET,
            KeyEvent.KEYCODE_RIGHT_BRACKET, KeyEvent.KEYCODE_BACKSLASH, KeyEvent.KEYCODE_SEMICOLON, KeyEvent.KEYCODE_APOSTROPHE,
            KeyEvent.KEYCODE_GRAVE, KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_SLASH)
        val plain = "-=[]\\;'`,./".indexOf(c)
        if (plain >= 0) return keys[plain] to false
        val shifted = "_+{}|:\"~<>?".indexOf(c)
        if (shifted >= 0) return keys[shifted] to true
        return null
    }

    /** Types one character as real key events; sticky modifiers are applied and then cleared. */
    fun typeChar(c: Char): Boolean {
        val (code, needsShift) = keyFor(c) ?: return false
        var m = takeMods()
        // with Ctrl/Alt held, a capital letter from the keyboard's auto-caps must not add Shift
        if (needsShift && !(c.isLetter() && m != 0)) m = m or KeyEvent.META_SHIFT_ON
        if (code == KeyEvent.KEYCODE_V && m == (KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)) pasteShortcut()
        else chord(code, m)
        return true
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        if (mods.bits != 0) outAttrs.inputType =
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        return object : InputConnectionWrapper(base, true) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                if (mods.bits != 0 && text.length == 1 && typeChar(text[0])) return true
                return super.commitText(text, newCursorPosition)
            }
            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
                if (mods.bits != 0 && text.isNotEmpty() && typeChar(text[text.length - 1])) return true
                return super.setComposingText(text, newCursorPosition)
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (mods.bits != 0 && scan.containsKey(event.keyCode)) {
                    if (event.action == KeyEvent.ACTION_DOWN) press(event.keyCode)
                    return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }
}
