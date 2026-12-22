package sy.sharaf.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.Editable
import android.widget.EditText

/**
 * Handles basic clipboard actions directly and safely for older Android text menus.
 */
class SafeEditText(context: Context) : EditText(context) {
    override fun onTextContextMenuItem(id: Int): Boolean {
        return when (id) {
            android.R.id.paste, android.R.id.pasteAsPlainText -> pasteFromClipboard()
            android.R.id.copy -> copySelection(cut = false)
            android.R.id.cut -> copySelection(cut = true)
            else -> runCatching { super.onTextContextMenuItem(id) }.getOrDefault(false)
        }
    }

    private fun clipboardManager(): ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    private fun pasteFromClipboard(): Boolean = runCatching {
        val manager = clipboardManager() ?: return false
        val clip = manager.primaryClip ?: return false
        if (clip.itemCount < 1) return false
        val value = clip.getItemAt(0).coerceToText(context) ?: return false
        val content = text
        val start = (selectionStart.takeIf { it >= 0 } ?: content.length).coerceIn(0, content.length)
        val end = (selectionEnd.takeIf { it >= 0 } ?: content.length).coerceIn(0, content.length)
        content.replace(minOf(start, end), maxOf(start, end), value)
        true
    }.getOrDefault(false)

    private fun copySelection(cut: Boolean): Boolean = runCatching {
        val content: Editable = text
        val start = minOf(selectionStart, selectionEnd).coerceAtLeast(0)
        val end = maxOf(selectionStart, selectionEnd).coerceAtMost(content.length)
        if (start >= end) return false
        val selected = content.subSequence(start, end).toString()
        val manager = clipboardManager() ?: return false
        manager.setPrimaryClip(ClipData.newPlainText("Sharaf", selected))
        if (cut) content.delete(start, end)
        true
    }.getOrDefault(false)
}
