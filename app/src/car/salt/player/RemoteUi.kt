package car.salt.player

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.*
import android.view.*
import android.widget.*
import java.util.*

internal class RemoteUi {
    @JvmField val home: Home
    @JvmField var active: Boolean = false
    @JvmField var swallowed: Int = 0
    @JvmField var confirming: ListView? = null
    @JvmField var confirmPosition: Int = 0
    @JvmField var longConfirm: Boolean = false
    @JvmField var hold: Runnable? = null
    @JvmField var screen: String = ""
    @JvmField var root: View? = null
    @JvmField val keys = IdentityHashMap<View, String>()
    @JvmField val touchFocus = HashSet<View>()
    @JvmField val saved: MutableMap<String, String> = HashMap<String, String>()
    @JvmField val songs: MutableMap<String, String> = HashMap<String, String>()

    constructor(h: Home) {
        home = h
    }

    fun scope(): String {
        return home.page + "|" + home.category + "|" + home.group + "|" + home.query + "|" + home.serverSearch
    }

    fun remember() {
        cancelHold()
        if (root == null || !active) {
            return
        }
        val focus: View? = root!!.findFocus()
        if (focus != null && keys.containsKey(focus)) {
            saved.put(screen, keys.getValue(focus))
        }
        if (focus is ListView) {
            val list: ListView = focus
            val item = list.selectedItem
            if (item is Track) {
                songs.put(screen, home.trackKey(item))
            }
        }
        if (saved.size > 64) {
            saved.clear()
            songs.clear()
        }
    }

    fun cancelHold() {
        if (hold != null) {
            home.timer.removeCallbacks(hold!!)
        }
        hold = null
        confirming = null
    }

    fun touch() {
        active = false
        cancelHold()
        for (v in touchFocus) {
            v.setFocusableInTouchMode(false)
        }
        touchFocus.clear()
    }

    fun longConfirm() {
        if (confirming == null || longConfirm) {
            return
        }
        val item: Any? = confirming!!.getSelectedItem()
        if (item is Track) {
            longConfirm = true
            home.trackMenu(item)
        }
    }

    fun highlight(color: Int): android.graphics.drawable.StateListDrawable {
        return highlight(color, false)
    }

    fun highlight(color: Int, circle: Boolean): android.graphics.drawable.StateListDrawable {
        val glow = android.graphics.drawable.GradientDrawable()
        glow.setColor((((color and 0xffffff)) or 0x22000000))
        glow.setCornerRadius((home.dp(8f)).toFloat())
        glow.setStroke(home.dp(2f), color)
        var focused: android.graphics.drawable.Drawable = glow
        if (circle) {
            glow.setShape(GradientDrawable.OVAL)
            focused = object : android.graphics.drawable.InsetDrawable(glow, 0) {

                override fun onBoundsChange(bounds: Rect) {
                    super.onBoundsChange(bounds)
                    val size: Int = Math.min(bounds.width(), bounds.height())
                    val left: Int = bounds.left + (bounds.width() - size) / 2
                    val top: Int = bounds.top + (bounds.height() - size) / 2
                    getDrawable()?.setBounds(left, top, left + size, top + size)
                }
            }
        }
        val d = android.graphics.drawable.StateListDrawable()
        d.addState(intArrayOf(android.R.attr.state_focused), focused)
        d.addState(intArrayOf(), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        return d
    }

    fun label(v: View): String {
        if (v is FrameLayout && "theme".equals(v.getTag())) {
            return "theme"
        }
        if (v === home.playIcon) {
            return "播放暂停"
        }
        if (v.getContentDescription() != null) {
            return v.getContentDescription()!!.toString()
        }
        if (v is TextView) {
            return v.getText().toString()
        }
        if (v is ViewGroup) {
            val g: ViewGroup = v
            for (i in 0 until g.getChildCount()) {
                val text: String = label(g.getChildAt(i))
                if (text.isNotEmpty()) {
                    return text
                }
            }
        }
        return ""
    }

    fun roundButton(v: View): Boolean {
        if (v is ImageView) {
            return v !== home.miniCover
        }
        if (v is FrameLayout) {
            val g: ViewGroup = v
            return g.getChildCount() == 1 && g.getChildAt(0) is ImageView
        }
        return false
    }

    fun bind(v: View, path: String, color: Int) {
        if (v is ListView) {
            val list: ListView = v
            keys.put(v, "list:" + path)
            list.setSelector(highlight(color))
            list.setDrawSelectorOnTop(true)
            return
        }
        if (v is ScrollView && v !== home.lyricScroll) {
            v.setFocusable(false)
        }
        if (v.isClickable() || v.isFocusable() || v is SeekBar || v === home.lyricScroll) {
            v.setFocusable(true)
            v.setForeground(highlight(color, roundButton(v)))
            val name: String = label(v)
            keys.put(v, (if (name.isEmpty()) path else name))
        }
        if (v is ViewGroup) {
            val g: ViewGroup = v
            for (i in 0 until g.getChildCount()) {
                bind(g.getChildAt(i), path + "/" + i, color)
            }
        }
    }

    fun install(color: Int) {
        root = home.root
        screen = scope()
        keys.clear()
        touchFocus.clear()
        val target = root ?: return
        bind(target, "root", color)
        target.post({
            if (root === target && active) {
                restore()
            }
        })
    }

    fun find(key: String?): View? {
        for (e in keys.entries) {
            if (e.value.equals(key) && e.key.isEnabled() && e.key.isShown()) {
                return e.key
            }
        }
        return null
    }

    fun restore() {
        var next: View? = find(saved.get(screen))
        if (next == null && home.page.equals("歌词")) {
            next = home.playIcon
        }
        if (next == null) {
            for (v in keys.keys) {
                if (v is ListView && v.getCount() > 0) {
                    next = v
                    break
                }
            }
        }
        if (next == null) {
            next = find("设置与日志")
        }
        if (next == null) {
            next = find("返回曲库")
        }
        if (next == null) {
            return
        }
        val list = next as? ListView
        val first: Int = (if (list == null) 0 else list.getFirstVisiblePosition())
        val top: Int = (if (list == null || list.getChildCount() == 0) 0 else list.getChildAt(0).getTop())
        next.setFocusableInTouchMode(true)
        touchFocus.add(next)
        next.requestFocusFromTouch()
        if (list == null || list.getCount() == 0) {
            return
        }
        val id: String? = songs.get(screen)
        if (id != null) {
            for (i in 0 until list.getCount()) {
                val item: Any? = list.getItemAtPosition(i)
                if (item is Track && home.trackKey(item) == id) {
                    list.setSelection(i)
                    return
                }
            }
        }
        if (list.getSelectedItemPosition() < first || list.getSelectedItemPosition() > list.getLastVisiblePosition()) {
            list.setSelectionFromTop(first, top)
        }
    }

    fun key(event: KeyEvent): Boolean {
        val code: Int = event.getKeyCode()
        val direction: Boolean = code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_RIGHT
        if (event.getAction() == KeyEvent.ACTION_UP && swallowed == code) {
            swallowed = 0
            return true
        }
        if (direction || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            active = true
            if (event.getAction() == KeyEvent.ACTION_DOWN && (root!!.findFocus() == null || !keys.containsKey(root!!.findFocus()))) {
                restore()
                swallowed = code
                return true
            }
        }
        val focus: View? = (if (root == null) null else root!!.findFocus())
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && focus is ListView && focus.getSelectedItem() is Track) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    cancelHold()
                    confirming = focus
                    confirmPosition = confirming!!.getSelectedItemPosition()
                    longConfirm = false
                    hold = Runnable { longConfirm() }
                    home.timer.postDelayed(hold!!, (ViewConfiguration.getLongPressTimeout()).toLong())
                } else {
                    longConfirm()
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                val list: ListView? = confirming
                val click: Boolean = !longConfirm && !event.isCanceled()
                val position: Int = confirmPosition
                cancelHold()
                if (click && list != null && list.getSelectedItemPosition() == position) {
                    list.performItemClick(list.getSelectedView(), position, list.getItemIdAtPosition(position))
                }
            }
            return true
        }
        if (direction && event.getAction() == KeyEvent.ACTION_DOWN) {
            cancelHold()
        }
        if (code == KeyEvent.KEYCODE_MENU && focus is ListView) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                val item: Any? = focus.getSelectedItem()
                if (item is Track) {
                    home.trackMenu(item)
                }
            }
            return true
        }
        return false
    }
}
