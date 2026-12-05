package lu.aaf.voicenotes

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

/**
 * "Black screen" mode: a full-screen black page at minimum brightness. The phone stays awake
 * and unlocked (no PIN needed to come back) while the screen looks off; recording continues.
 * Double-tap anywhere to leave.
 */
class BlackScreenActivity : AppCompatActivity() {

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.0f } // minimum backlight
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val hint = TextView(this).apply {
            setTextColor(Color.rgb(60, 60, 60)) // barely visible on purpose
            textSize = 12f
            gravity = Gravity.CENTER
            text = "Double-tap pour quitter"
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(hint, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM).apply { bottomMargin = (48 * resources.displayMetrics.density).toInt() })
        }
        setContentView(root)

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean { finish(); return true }
        })
        root.setOnTouchListener { _, e -> detector.onTouchEvent(e) }

        // Faint status: a dim red "●" while recording, so you can tell at a glance.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                RecState.flow.collect { st ->
                    hint.text = (if (st.recording) "● " else "") + "Double-tap pour quitter"
                    hint.setTextColor(if (st.recording) Color.rgb(90, 20, 20) else Color.rgb(60, 60, 60))
                }
            }
        }
    }
}
