// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.app.Dialog
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.StateSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import com.hongguotv.core.ContentType
import com.hongguotv.core.FocusGrid
import com.hongguotv.core.Genre
import com.hongguotv.core.L10n

internal class GenrePickerDialog(
    private val activity: Activity,
    val contentType: ContentType,
    private val current: Genre?,
    private val onChoice: (Genre?) -> Unit,
) : Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar) {
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private val decor = activity.window.decorView
    private val visibleFrame = Rect().also(decor::getWindowVisibleDisplayFrame)
    private fun available(visible: Int, measured: Int, display: Int) =
        minOf(visible.takeIf { it > 0 } ?: display, measured.takeIf { it > 0 } ?: display)

    private val availableWidth = available(visibleFrame.width(), decor.width, activity.resources.displayMetrics.widthPixels)
    private val availableHeight = available(visibleFrame.height(), decor.height, activity.resources.displayMetrics.heightPixels)
    private val panelWidth = minOf(dp(760), (availableWidth * .90f).toInt()).coerceAtLeast(1)
    private val maxHeight = (availableHeight * .86f).toInt().coerceAtLeast(1)
    private val horizontalPadding = dp(if (panelWidth < dp(480)) 16 else 24)
    private val verticalPadding = dp(if (maxHeight < dp(200)) 8 else 20)
    private val gap = dp(8)
    private val heading = TvDialog.title(activity, L10n.trFmt("选择{0}题材", L10n.tr(contentType.label))).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, 0, 0, dp(12))
    }
    private val items = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(activity).apply {
        isFocusable = false
        isSmoothScrollingEnabled = false
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        setPadding(0, 0, gap, 0)
        addView(items, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val panel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = TvStyle.shape(activity, TvStyle.surface, TvStyle.outline, TvStyle.Radius.XL)
        setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
        addView(heading, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    init {
        setContentView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setCanceledOnTouchOutside(true)
        window?.apply {
            setGravity(Gravity.CENTER)
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
            decorView.systemUiVisibility = decor.systemUiVisibility
        }
        setOnKeyListener { _, keyCode, event ->
            val direction = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> "left"
                KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
                KeyEvent.KEYCODE_DPAD_UP -> "up"
                KeyEvent.KEYCODE_DPAD_DOWN -> "down"
                else -> return@setOnKeyListener false
            }
            // 实体遥控也逐格移焦点，由 ScrollView 跟随焦点滚动。
            if (event.action == KeyEvent.ACTION_DOWN) TvDialog.dispatchRemoteKey(this, direction)
            true
        }
        items.addView(TvDialog.body(activity, "正在加载…"))
        resize()
    }

    override fun show() {
        super.show()
        TvDialog.register(this)
    }

    fun showGenres(genres: List<Genre>) {
        items.removeAllViews()
        val choices = listOf(null) + genres
        val selected = choices.indexOfFirst { it?.slug == current?.slug }
        val columns = ((panelWidth - 2 * horizontalPadding) / (dp(132) + gap)).coerceIn(1, 4)
        val rows = choices.mapIndexed { index, genre ->
            option(genre?.name ?: "全部题材", index == selected) {
                if (isShowing) {
                    dismiss()
                    onChoice(genre)
                }
            }
        }.chunked(columns)
        val focusGrid = FocusGrid(rows.map { it.size })
        rows.forEachIndexed { rowIndex, buttons ->
            val row = LinearLayout(activity)
            repeat(columns) { column ->
                row.addView(buttons.getOrNull(column) ?: Space(activity), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (column > 0) leftMargin = gap
                })
            }
            items.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (rowIndex > 0) topMargin = gap
            })
            buttons.forEachIndexed { column, button ->
                fun target(cell: FocusGrid.Cell?) = cell?.let { rows[it.row][it.col].id } ?: button.id
                button.nextFocusLeftId = target(focusGrid.left(rowIndex, column))
                button.nextFocusRightId = target(focusGrid.right(rowIndex, column))
                button.nextFocusUpId = target(focusGrid.up(rowIndex, column))
                button.nextFocusDownId = target(focusGrid.down(rowIndex, column))
            }
        }
        resize()
        val focus = selected.coerceAtLeast(0)
        rows[focus / columns][focus % columns].requestFocus()
    }

    fun showLoadError() {
        heading.text = L10n.tr("题材暂不可用")
        items.removeAllViews()
        items.addView(TvDialog.body(activity, "题材列表加载失败，请稍后重试。"))
        val close = option("知道了", false, ::dismiss)
        items.addView(close, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        resize()
        close.requestFocus()
    }

    private fun option(label: String, selected: Boolean, onClick: () -> Unit) = Button(activity).apply {
        id = View.generateViewId()
        text = L10n.tr(label)
        textSize = 15f
        isAllCaps = false
        minLines = 2
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        gravity = Gravity.CENTER
        minimumWidth = 0
        minWidth = 0
        minHeight = dp(54)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextColor(TvStyle.text)
        isSelected = selected
        setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        isFocusableInTouchMode = true
        stateListAnimator = null
        val fill = if (selected) TvStyle.selectedSurface else TvStyle.surface
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), TvStyle.shape(activity,
                if (selected) fill else TvStyle.raised, TvStyle.accent))
            addState(StateSet.WILD_CARD, TvStyle.shape(activity, fill, TvStyle.outline))
        }
        setOnClickListener { onClick() }
    }

    private fun resize() {
        val scrollParams = scroll.layoutParams
        scrollParams.height = WRAP_CONTENT
        scroll.layoutParams = scrollParams
        panel.measure(View.MeasureSpec.makeMeasureSpec(panelWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val height = minOf(panel.measuredHeight, maxHeight)
        // 先按真实宽度量出文字和行高，只压缩题材滚动区。
        scrollParams.height = (scroll.measuredHeight - (panel.measuredHeight - height)).coerceAtLeast(1)
        scroll.layoutParams = scrollParams
        window?.setLayout(panelWidth, height)
    }
}
