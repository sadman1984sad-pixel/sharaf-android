package sy.sharaf.app

import android.app.Instrumentation
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.text.Selection
import android.text.Spannable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LegacyTextInputCompatibilityTest {
    @get:Rule
    val activityRule = ActivityTestRule(MainActivity::class.java, false, false)

    @Test
    fun testLongPressAndClipboardCompatibilityOnApi19() {
        val hostActivity = activityRule.launchActivity(Intent())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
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

        // Exercise a real touch-and-hold gesture on the legacy EditText path.
        sendLongPress(instrumentation, normalField)
        assertFalse("The Activity must remain alive after a long press.", hostActivity.isFinishing)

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
            assertFalse(
                "Password text must never be copied to the clipboard.",
                passwordField.onTextContextMenuItem(android.R.id.copy)
            )

            Selection.setSelection(preview.text as Spannable, 0, preview.text.length)
            assertTrue(preview.onTextContextMenuItem(android.R.id.copy))
            assertEquals("*150*2#", manager.primaryClip!!.getItemAt(0).text.toString())
        }
        assertFalse("The Activity must remain alive after clipboard actions.", hostActivity.isFinishing)
    }

    private fun sendLongPress(instrumentation: Instrumentation, view: View) {
        lateinit var downTime: Long
        instrumentation.runOnMainSync {
            assertTrue("Test view must be visible.", view.isShown)
            view.requestFocus()
            val x = view.width / 2f
            val y = view.height / 2f
            downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(
                downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0
            )
            // Dispatch to the target view directly: API 19 does not grant the
            // instrumentation process INJECT_EVENTS for cross-window input.
            view.dispatchTouchEvent(down)
            down.recycle()
        }

        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 350L)

        instrumentation.runOnMainSync {
            val up = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                view.width / 2f, view.height / 2f, 0
            )
            view.dispatchTouchEvent(up)
            up.recycle()
        }
        instrumentation.waitForIdleSync()
    }
}
