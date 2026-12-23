package sy.sharaf.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.Spannable
import android.view.ActionMode
import android.view.Menu
import android.view.View
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView

/**
 * Keeps Android's normal text selection first, but isolates clipboard operations
 * from OEM clipboard implementations that can throw on older Samsung firmware.
 */
internal object SafeTextInputCompatibility {
    private const val MENU_SELECT_ALL = 0x534801
    private const val MENU_COPY = 0x534802
    private const val MENU_CUT = 0x534803
    private const val MENU_PASTE = 0x534804

    fun handleContextMenuItem(view: TextView, itemId: Int): Boolean? = try {
        when (itemId) {
            android.R.id.copy -> copySelection(view, cut = false)
            android.R.id.cut -> if (view is EditText && !isPasswordField(view)) {
                copySelection(view, cut = true)
            } else false
            android.R.id.paste -> if (view is EditText) pasteSelection(view) else false
            android.R.id.selectAll -> selectAll(view)
            else -> null
        }
    } catch (_: RuntimeException) {
        false
    } catch (_: LinkageError) {
        false
    }

    private fun clipboard(view: View): ClipboardManager? =
        view.context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    private fun isPasswordField(view: EditText): Boolean {
        val input = view.inputType
        val inputClass = input and InputType.TYPE_MASK_CLASS
        val variation = input and InputType.TYPE_MASK_VARIATION
        return (inputClass == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
            (inputClass == InputType.TYPE_CLASS_NUMBER &&
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    private fun copySelection(view: TextView, cut: Boolean): Boolean {
        val editable = if (cut) view as? EditText else null
        if (cut && (editable == null || isPasswordField(editable))) return false
        if (view is EditText && isPasswordField(view)) return false

        val start = view.selectionStart
        val end = view.selectionEnd
        if (start < 0 || end < 0 || start == end) return false
        val from = minOf(start, end).coerceIn(0, view.text.length)
        val to = maxOf(start, end).coerceIn(0, view.text.length)
        if (from >= to) return false

        val manager = clipboard(view) ?: return false
        manager.setPrimaryClip(ClipData.newPlainText("Sharaf", view.text.subSequence(from, to)))
        if (cut) editable!!.text.delete(from, to)
        return true
    }

    private fun pasteSelection(view: EditText): Boolean {
        val manager = clipboard(view) ?: return false
        val clip = manager.primaryClip ?: return false
        if (clip.itemCount < 1) return false
        val value = clip.getItemAt(0).coerceToText(view.context) ?: return false
        val content: Editable = view.text
        val rawStart = view.selectionStart
        val rawEnd = view.selectionEnd
        val from = if (rawStart < 0) content.length else minOf(rawStart, rawEnd).coerceIn(0, content.length)
        val to = if (rawEnd < 0) content.length else maxOf(rawStart, rawEnd).coerceIn(0, content.length)
        content.replace(from, to, value)
        return true
    }

    private fun selectAll(view: TextView): Boolean {
        return try {
            if (view is EditText) {
                view.setSelection(0, view.text.length)
            } else {
                val spannable = view.text as? Spannable ?: return false
                Selection.setSelection(spannable, 0, spannable.length)
            }
            true
        } catch (_: RuntimeException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    fun showFallbackMenu(view: TextView) {
        try {
            val popup = PopupMenu(view.context, view)
            popup.menu.add(Menu.NONE, MENU_SELECT_ALL, 0, "تحديد الكل")
            if (view is EditText) {
                if (!isPasswordField(view)) {
                    popup.menu.add(Menu.NONE, MENU_COPY, 1, "نسخ")
                    popup.menu.add(Menu.NONE, MENU_CUT, 2, "قص")
                }
                popup.menu.add(Menu.NONE, MENU_PASTE, 3, "لصق")
            } else {
                popup.menu.add(Menu.NONE, MENU_COPY, 1, "نسخ")
            }
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_SELECT_ALL -> selectAll(view)
                    MENU_COPY -> handleContextMenuItem(view, android.R.id.copy) == true
                    MENU_CUT -> handleContextMenuItem(view, android.R.id.cut) == true
                    MENU_PASTE -> handleContextMenuItem(view, android.R.id.paste) == true
                    else -> false
                }
            }
            popup.show()
        } catch (_: RuntimeException) {
            // Never let a vendor popup implementation close the application.
        } catch (_: LinkageError) {
            // Older vendor ROMs may omit optional menu APIs.
        }
    }
}


class SafeEditText(context: Context) : EditText(context) {
    override fun onTextContextMenuItem(id: Int): Boolean {
        val handled = SafeTextInputCompatibility.handleContextMenuItem(this, id)
        if (handled != null) return handled
        return try {
            super.onTextContextMenuItem(id)
        } catch (_: RuntimeException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    override fun startActionMode(callback: ActionMode.Callback): ActionMode? {
        return try {
            super.startActionMode(callback)
        } catch (_: RuntimeException) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            null
        } catch (_: LinkageError) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            null
        }
    }

    override fun performLongClick(): Boolean {
        return try {
            super.performLongClick()
        } catch (_: RuntimeException) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            true
        } catch (_: LinkageError) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            true
        }
    }
}

class SafeAutoCompleteTextView(context: Context) : AutoCompleteTextView(context) {
    override fun onTextContextMenuItem(id: Int): Boolean {
        val handled = SafeTextInputCompatibility.handleContextMenuItem(this, id)
        if (handled != null) return handled
        return try {
            super.onTextContextMenuItem(id)
        } catch (_: RuntimeException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    override fun startActionMode(callback: ActionMode.Callback): ActionMode? {
        return try {
            super.startActionMode(callback)
        } catch (_: RuntimeException) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            null
        } catch (_: LinkageError) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            null
        }
    }

    override fun performLongClick(): Boolean {
        return try {
            super.performLongClick()
        } catch (_: RuntimeException) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            true
        } catch (_: LinkageError) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            true
        }
    }
}

class SafeSelectableTextView(context: Context) : TextView(context) {
    override fun onTextContextMenuItem(id: Int): Boolean {
        val handled = SafeTextInputCompatibility.handleContextMenuItem(this, id)
        if (handled != null) return handled
        return try {
            super.onTextContextMenuItem(id)
        } catch (_: RuntimeException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    override fun startActionMode(callback: ActionMode.Callback): ActionMode? {
        return try {
            super.startActionMode(callback)
        } catch (_: RuntimeException) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            null
        } catch (_: LinkageError) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            null
        }
    }

    override fun performLongClick(): Boolean {
        return try {
            super.performLongClick()
        } catch (_: RuntimeException) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            true
        } catch (_: LinkageError) {
            SafeTextInputCompatibility.showFallbackMenu(this)
            true
        }
    }
}
