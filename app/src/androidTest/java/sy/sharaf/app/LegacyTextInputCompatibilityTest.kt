package sy.sharaf.app

import android.content.ClipData
import android.content.Context
import android.os.SystemClock
import android.test.ActivityInstrumentationTestCase2
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.text.InputType
import android.text.Selection
import android.text.Spannable

@Suppress("DEPRECATION")
class LegacyTextInputCompatibilityTest :
    ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {

    fun testLongPressAndClipboardCompatibilityOnApi19() {
        val hostActivity = activity
        SystemClock.sleep(3_400L)

        lateinit var normalField: SafeEditText
        lateinit var phoneField: SafeAutoCompleteTextView
        lateinit var passwordField: SafeEditText
        lateinit var preview: SafeSelectableTextView
        lateinit var container: LinearLayout

        instrumentation.runOnMainSync {
            container = LinearLayout(hostActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(8, 8, 8, 8)
            }
            val fieldHeight = (64 * hostActivity.resources.displayMetrics.density).toInt()
            normalField = SafeEditText(hostActivity).apply {
                hint = "اسم العميل"
                setText("العميل *150*2#")
                minHeight = fieldHeight
            }
            phoneField = SafeAutoCompleteTextView(hostActivity).apply {
                hint = "رقم الهاتف"
                inputType = InputType.TYPE_CLASS_PHONE
                setText("0991234567")
                minHeight = fieldHeight
            }
            passwordField = SafeEditText(hostActivity).apply {
                hint = "الرمز السري"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText("Secret123")
                minHeight = fieldHeight
            }
            preview = SafeSelectableTextView(hostActivity).apply {
                text = "*150*2#"
                setTextIsSelectable(true)
                minHeight = fieldHeight
            }
            container.addView(normalField, LinearLayout.LayoutParams(-1, fieldHeight))
            container.addView(phoneField, LinearLayout.LayoutParams(-1, fieldHeight))
            container.addView(passwordField, LinearLayout.LayoutParams(-1, fieldHeight))
            container.addView(preview, LinearLayout.LayoutParams(-1, fieldHeight))
            hostActivity.addContentView(
                container,
                FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
            )
        }
        instrumentation.waitForIdleSync()

        // Exercise a real touch-and-hold gesture on the Samsung-style EditText path.
        sendLongPress(normalField)
        assertFalse("The Activity must remain alive after a long press.", hostActivity.isFinishing)

        var clipboardChecksPassed = false
        instrumentation.runOnMainSync {
            val manager = hostActivity.getSystemService(Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager

            normalField.setText("العميل *150*2#")
            val codeStart = normalField.text.indexOf("*")
            normalField.setSelection(codeStart, normalField.text.length)
            assertTrue(normalField.onTextContextMenuItem(android.R.id.copy))
            assertEquals("*150*2#", manager.primaryClip!!.getItemAt(0).text.toString())

            manager.setPrimaryClip(ClipData.newPlainText("test", "09*150#"))
            normalField.setSelection(0, 0)
            assertTrue(normalField.onTextContextMenuItem(android.R.id.paste))
            assertTrue(normalField.text.toString().startsWith("09*150#"))

            phoneField.setText("0991234567")
            phoneField.setSelection(0, phoneField.text.length)
            assertTrue(phoneField.onTextContextMenuItem(android.R.id.copy))
            assertEquals("0991234567", manager.primaryClip!!.getItemAt(0).text.toString())

            passwordField.setSelection(0, passwordField.text.length)
            assertFalse("Password text must never be copied to the clipboard.",
                passwordField.onTextContextMenuItem(android.R.id.copy))

            Selection.setSelection(preview.text as Spannable, 0, preview.text.length)
            assertTrue(preview.onTextContextMenuItem(android.R.id.copy))
            assertEquals("*150*2#", manager.primaryClip!!.getItemAt(0).text.toString())
            clipboardChecksPassed = true
        }
        assertTrue(clipboardChecksPassed)
        assertFalse("The Activity must remain alive after clipboard actions.", hostActivity.isFinishing)
    }

    private fun sendLongPress(view: View) {
        val location = IntArray(2)
        instrumentation.runOnMainSync {
            assertTrue("Test view must be visible.", view.isShown)
            view.requestFocus()
            view.getLocationOnScreen(location)
        }
        val x = location[0] + (view.width / 2f)
        val y = location[1] + (view.height / 2f)
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0
        )
        instrumentation.sendPointerSync(down)
        down.recycle()

        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 350L)

        val up = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0
        )
        instrumentation.sendPointerSync(up)
        up.recycle()
        instrumentation.waitForIdleSync()
    }
}
