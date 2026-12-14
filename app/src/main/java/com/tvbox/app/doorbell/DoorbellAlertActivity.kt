package com.tvbox.app.doorbell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 门铃横幅的独立窗口（右上角轻提示版）。
 *
 * 为什么不用 Compose 里那个横幅：播放器是 SurfaceView，独立图层由 SurfaceFlinger 直接贴屏，
 * Compose 画在同一窗口的面板会被它盖住——所以「日志说横幅已推送、人却说没弹窗」。
 * 换成一个半透明 Activity：不抢焦点（FLAG_NOT_FOCUSABLE）、不挡按键（FLAG_NOT_TOUCHABLE），
 * 视频继续播，横幅在右上角淡入、6 秒后淡出。
 */
class DoorbellAlertActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val dismissTask = Runnable { finish() }
    private val fadeOutTask = Runnable {
        card?.animate()?.alpha(0f)?.setDuration(FADE_OUT_MS)?.withEndAction(dismissTask)?.start()
    }
    private var card: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(GradientDrawable().apply { setColor(Color.TRANSPARENT) })
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
        )
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)

        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "门铃" }
        val message = intent.getStringExtra(EXTRA_MESSAGE).orEmpty().ifBlank { "有客人来了" }
        val footer = intent.getStringExtra(EXTRA_FOOTER).orEmpty()

        // 记下窗口存活窗口期：播放页据此判断"这次 onPause 是门铃盖上来，不是用户离开"
        showingUntil = SystemClock.elapsedRealtime() + SHOW_MS + 1_500L

        setContentView(buildLayout(title, message, footer))
        handler.postDelayed(fadeOutTask, SHOW_MS - FADE_OUT_MS)
    }

    private fun buildLayout(title: String, message: String, footer: String): FrameLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(20), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#E6161C20"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
        }

        row.addView(BellBadgeView(this), LinearLayout.LayoutParams(dp(34), dp(34)).apply {
            marginEnd = dp(14)
        })

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(textView(title, 18f, Color.WHITE, true))
        column.addView(textView(message, 13f, Color.parseColor("#B9C4CA"), false).apply {
            setPadding(0, dp(3), 0, 0)
        })
        if (footer.isNotBlank()) {
            column.addView(textView(footer, 11f, Color.parseColor("#7C878E"), false).apply {
                setPadding(0, dp(2), 0, 0)
            })
        }
        row.addView(column, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))

        // 起始透明并略微上移，随后淡入下落到位
        row.alpha = 0f
        row.translationY = -dp(10).toFloat()
        row.post {
            row.animate().alpha(1f).translationY(0f).setDuration(FADE_IN_MS).start()
        }
        card = row

        return FrameLayout(this).apply {
            addView(row, FrameLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(28)
                marginEnd = dp(36)
            })
        }
    }

    private fun textView(value: String, sp: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
            gravity = Gravity.START
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        handler.removeCallbacks(dismissTask)
        handler.removeCallbacks(fadeOutTask)
        super.onDestroy()
    }

    /** 绿色圆底 + 铃铛，纯 Canvas 绘制，不依赖 emoji 字体。 */
    private class BellBadgeView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334ADE80")
            style = Paint.Style.FILL
        }
        private val bellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9FF0C4")
            style = Paint.Style.FILL
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            canvas.drawCircle(w / 2f, h / 2f, minOf(w, h) / 2f, bgPaint)

            val s = minOf(w, h) / 24f
            val dx = (w - 24f * s) / 2f
            val dy = (h - 24f * s) / 2f
            path.reset()
            path.moveTo(dx + 12f * s, dy + 4.2f * s)
            path.cubicTo(dx + 8.9f * s, dy + 4.2f * s, dx + 6.6f * s, dy + 6.8f * s, dx + 6.6f * s, dy + 10.2f * s)
            path.lineTo(dx + 6.6f * s, dy + 13.6f * s)
            path.lineTo(dx + 4.7f * s, dy + 16.2f * s)
            path.lineTo(dx + 19.3f * s, dy + 16.2f * s)
            path.lineTo(dx + 17.4f * s, dy + 13.6f * s)
            path.lineTo(dx + 17.4f * s, dy + 10.2f * s)
            path.cubicTo(dx + 17.4f * s, dy + 6.8f * s, dx + 15.1f * s, dy + 4.2f * s, dx + 12f * s, dy + 4.2f * s)
            path.close()
            canvas.drawPath(path, bellPaint)
            canvas.drawCircle(dx + 12f * s, dy + 18.6f * s, 1.5f * s, bellPaint)
        }
    }

    companion object {
        private const val SHOW_MS = 6_000L
        private const val FADE_IN_MS = 220L
        private const val FADE_OUT_MS = 260L
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_MESSAGE = "message"
        private const val EXTRA_FOOTER = "footer"

        /** 横幅窗口的可见截止时刻（elapsedRealtime）。0 表示当前没有横幅。 */
        @Volatile
        private var showingUntil = 0L

        /**
         * 横幅是否正盖在播放页上。
         *
         * 这是透明的独立窗口，压在正在播放的页面上只会让它走 onPause（不走 onStop）。
         * 播放页的老逻辑是"一 onPause 就暂停"，于是门铃一响视频就停——用户明确不允许。
         * 播放页用这个标记把自己那次 onPause 排除掉，视频继续播；真正退到后台（onStop）照旧暂停。
         */
        fun isShowing(): Boolean = SystemClock.elapsedRealtime() < showingUntil

        /** 给 Service 用：拉起横幅窗口。失败返回 false，调用方自行兜底。 */
        fun show(context: Context, title: String, message: String, footer: String): Boolean {
            // 必须先置位再 startActivity：Activity 的启动顺序是「前一个页面 onPause → 新页面 onCreate」，
            // 等 onCreate 再置位就晚了，播放页那一次 onPause 已经按老逻辑把视频暂停了（1.9.15 就栽在这）。
            showingUntil = SystemClock.elapsedRealtime() + SHOW_MS + 1_500L
            return runCatching {
                context.startActivity(
                    Intent(context, DoorbellAlertActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                        )
                        putExtra(EXTRA_TITLE, title)
                        putExtra(EXTRA_MESSAGE, message)
                        putExtra(EXTRA_FOOTER, footer)
                    },
                )
                true
            }.getOrDefault(false)
        }
    }
}