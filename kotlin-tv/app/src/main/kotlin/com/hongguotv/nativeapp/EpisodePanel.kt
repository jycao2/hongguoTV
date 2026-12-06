// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.*
import com.hongguotv.core.L10n

/** A remote-accessible side panel; selecting a number is the only action that changes episodes. */
class EpisodePanel(
    private val activity: Activity,private val count: Int,private val current: Int,
    private val locate: (Int,View,(Int)->Unit)->Unit,
    private val select: (Int)->Unit,private val closed: ()->Unit
) {
    private val dialog=Dialog(activity,android.R.style.Theme_Translucent_NoTitleBar)
    private var group=current/20
    private var focused=current
    private fun dp(n: Int)=(n*activity.resources.displayMetrics.density).toInt()
    private fun label(value: String,size: Float=16f)=TextView(activity).apply { text=L10n.tr(value); textSize=size; setTextColor(TvStyle.text); includeFontPadding=false; setPadding(dp(8),dp(4),dp(8),dp(4)) }
    private fun button(value: String,active: Boolean=false,action: ()->Unit)=label(value,15f).apply {
        id=View.generateViewId(); gravity=Gravity.CENTER; minHeight=dp(40); isFocusable=true; isFocusableInTouchMode=true
        fun paint(focus: Boolean) {
            background=GradientDrawable().apply {
                setColor(if(focus) TvStyle.accent else if(active) TvStyle.selectedSurface else TvStyle.surface)
                cornerRadius=dp(12).toFloat()
                setStroke(dp(1),if(focus) TvStyle.accent else TvStyle.outline)
            }
            setTextColor(if(focus) TvStyle.background else if(active) TvStyle.accent else TvStyle.text)
            setTypeface(null,if(focus || active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        paint(false); setOnFocusChangeListener { _,hasFocus -> paint(hasFocus) }; setOnClickListener { action() }
    }
    fun show() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setOnDismissListener { closed() }
        render()
        dialog.window?.apply {
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.55f)
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            attributes=attributes.apply { x=(activity.resources.displayMetrics.widthPixels*.04f).toInt() }
            setLayout(minOf(dp(540),(activity.resources.displayMetrics.widthPixels*.82f).toInt()),(activity.resources.displayMetrics.heightPixels*.9f).toInt())
        }
        dialog.show()
        // 选集面板是独立 Dialog 窗口，必须显式登记，手机遥控才能操作宫格
        TvDialog.register(dialog)
    }
    fun dismiss()=dialog.dismiss()
    private fun render() {
        val content=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(20),dp(14),dp(20),dp(14))
            background=GradientDrawable().apply {
                setColor(TvStyle.surface)
                cornerRadius=dp(20).toFloat()
                setStroke(dp(1),TvStyle.outline)
            }
        }
        content.addView(label("选集  /  正在看第 ${current+1} 集",18f).apply {
            setTypeface(null,android.graphics.Typeface.BOLD)
            setPadding(0,0,0,dp(8))
        })
        val actions=LinearLayout(activity)
        val close=button("关闭") { dismiss() }
        lateinit var jump: TextView
        jump=button("跳转集数") { locate(focused,jump) { target -> focused=target; group=target/20; render() } }
        listOf(close,jump).forEach { actions.addView(it,LinearLayout.LayoutParams(0,-2,1f).apply { setMargins(dp(3),dp(3),dp(3),dp(3)) }) }
        content.addView(actions)
        val paging=LinearLayout(activity)
        val previous=button("‹ 上一组") { group--; focused=group*20; render() }.apply { isEnabled=group>0; isFocusable=isEnabled; alpha=if(isEnabled) 1f else .4f }
        val next=button("下一组 ›") { group++; focused=group*20; render() }.apply { isEnabled=(group+1)*20<count; isFocusable=isEnabled; alpha=if(isEnabled) 1f else .4f }
        listOf(previous,next).forEach { paging.addView(it,LinearLayout.LayoutParams(0,-2,1f).apply { setMargins(dp(3),dp(3),dp(3),dp(3)) }) }
        content.addView(paging)
        content.addView(label("第 ${group*20+1}—${minOf((group+1)*20,count)} 集 / 共 $count 集",13f).apply {
            setTextColor(TvStyle.muted)
            setPadding(dp(2),dp(4),0,dp(4))
        })
        val scroll=ScrollView(activity).apply {
            isVerticalScrollBarEnabled=true
            isScrollbarFadingEnabled=false
            scrollBarStyle=View.SCROLLBARS_INSIDE_INSET
        }
        val grid=LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL }; scroll.addView(grid)
        content.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val cells=mutableListOf<TextView>()
        (group*20 until minOf((group+1)*20,count)).toList().chunked(5).forEach { indexes ->
            val row=LinearLayout(activity)
            indexes.forEach { index ->
                val cell=button("${index+1}",index==current) { select(index) }
                cell.contentDescription="第 ${index+1} 集"+(if(index==current) "，当前播放" else "")
                row.addView(cell,LinearLayout.LayoutParams(0,-2,1f).apply { setMargins(dp(3),dp(3),dp(3),dp(3)) }); cells+=cell
            }
            repeat(5-indexes.size) { row.addView(Space(activity),LinearLayout.LayoutParams(0,1,1f)) }
            grid.addView(row)
        }
        cells.forEachIndexed { i,cell ->
            cell.nextFocusLeftId=cells[if(i%5==0) i else i-1].id
            cell.nextFocusRightId=cells[if(i%5==4 || i==cells.lastIndex) i else i+1].id
            cell.nextFocusUpId=if(i>=5) cells[i-5].id else if(i<3 && previous.isFocusable) previous.id else if(next.isFocusable) next.id else jump.id
            cell.nextFocusDownId=cells[if(i+5<cells.size) i+5 else if(i/5<cells.lastIndex/5) cells.lastIndex else i].id
        }
        previous.nextFocusUpId=close.id; next.nextFocusUpId=jump.id
        previous.nextFocusDownId=cells.first().id; next.nextFocusDownId=cells[minOf(4,cells.lastIndex)].id
        close.nextFocusDownId=if(previous.isFocusable) previous.id else cells.first().id
        jump.nextFocusDownId=if(next.isFocusable) next.id else cells[minOf(4,cells.lastIndex)].id
        close.nextFocusLeftId=close.id; close.nextFocusRightId=jump.id; jump.nextFocusLeftId=close.id; jump.nextFocusRightId=jump.id
        dialog.setContentView(content)
        cells[(focused-group*20).coerceIn(0,cells.lastIndex)].requestFocus()
    }
}
