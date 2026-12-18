package com.metrokeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import com.metrokeyboard.ui.Fonts
import com.metrokeyboard.ui.MetroTheme
import com.metrokeyboard.ui.Skin

/** The emoji keyboard: a grid per category with the category bar along the bottom, as on Windows 10 Mobile. */
@SuppressLint("ViewConstructor")
class EmojiPanel(context: Context, private val prefs: android.content.SharedPreferences) : LinearLayout(context) {
    var onEmoji: ((String) -> Unit)? = null
    var onBackToLetters: (() -> Unit)? = null
    var onBackspace: (() -> Unit)? = null
    var onBackspaceRepeat: ((Boolean) -> Unit)? = null
    /** incognito field: emoji used here are not added to the recents */
    var incognito = false

    private val dp = resources.displayMetrics.density
    private val grid = GridView(context)
    private val bar = LinearLayout(context)
    private var category = 1
    private var theme: MetroTheme? = null
    var panelHeight = 0
        set(v) { field = v; requestLayout() }

    private val recents: MutableList<String> =
        prefs.getString(PREF_RECENT, null)?.split('\u0001')?.filter { it.isNotEmpty() }?.toMutableList() ?: mutableListOf()

    init {
        orientation = VERTICAL
        grid.numColumns = GridView.AUTO_FIT
        grid.columnWidth = (48 * dp).toInt()
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.verticalSpacing = 0
        grid.isVerticalScrollBarEnabled = false
        grid.selector = android.graphics.drawable.ColorDrawable(0)
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        bar.orientation = HORIZONTAL
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, (48 * dp).toInt()))
        if (recents.isEmpty()) category = 1 else category = 0
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (panelHeight > 0) MeasureSpec.makeMeasureSpec(panelHeight, MeasureSpec.EXACTLY) else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, h)
    }

    private var builtFor: MetroTheme? = null

    /** cheap: the grid is only (re)built when the panel is actually opened */
    fun applyTheme(t: MetroTheme) {
        theme = t
        if (visibility == VISIBLE) ensureBuilt()
    }

    fun ensureBuilt() {
        val t = theme ?: return
        if (builtFor == t) return
        builtFor = t
        if (Skin.CHANNEL) background = PinstripeDrawable(t, dp) else setBackgroundColor(t.background)
        showCategory(category)
    }

    private fun buildBar() {
        val t = theme ?: return
        bar.removeAllViews()
        val gap = (2 * dp).toInt()
        fun cell(label: String, functional: Boolean, onClick: () -> Unit, weight: Float = 1f): TextView =
            TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length > 2) 15f else 20f)
                typeface = Fonts.regular(context)
                setTextColor(t.text)
                if (Skin.CHANNEL) background = PanelTileDrawable(t, dp, if (functional) t.functionKey else t.letterKey)
                else setBackgroundColor(if (functional) t.functionKey else t.letterKey)
                setOnClickListener { onClick() }
                bar.addView(this, LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply { setMargins(gap, gap, gap, gap) })
            }
        cell("abc", true, { onBackToLetters?.invoke() }, 1.5f)
        CATEGORIES.forEachIndexed { i, (icon, _) ->
            val c = cell(icon, false, { showCategory(i) })
            if (i == category) {
                if (Skin.CHANNEL) (c.background as? PanelTileDrawable)?.selected = true
                else c.setBackgroundColor(t.accent)
            }
        }
        val back = cell("⌫", true, {}, 1.5f)
        back.setOnTouchListener { v, e ->
            if (Skin.CHANNEL) when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { (v.background as? PanelTileDrawable)?.held = true; onBackspace?.invoke(); onBackspaceRepeat?.invoke(true) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { (v.background as? PanelTileDrawable)?.held = false; onBackspaceRepeat?.invoke(false) }
            } else when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.setBackgroundColor(t.accent); onBackspace?.invoke(); onBackspaceRepeat?.invoke(true) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.setBackgroundColor(t.functionKey); onBackspaceRepeat?.invoke(false) }
            }
            true
        }
    }

    private fun showCategory(i: Int) {
        category = i
        val list = if (i == 0) recents.toList() else CATEGORIES[i].second.split(' ')
        grid.adapter = Adapter(list)
        buildBar()
    }

    private fun remember(e: String) {
        if (incognito) return
        recents.remove(e)
        recents.add(0, e)
        while (recents.size > 32) recents.removeAt(recents.lastIndex)
        prefs.edit().putString(PREF_RECENT, recents.joinToString("\u0001")).apply()
    }

    private inner class Adapter(val items: List<String>) : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val t = theme!!
            val tv = (convertView as? TextView) ?: TextView(context).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * dp).toInt())
            }
            val e = items[position]
            tv.text = e
            tv.setTextColor(t.text)
            if (Skin.CHANNEL) {
                // no tile at rest: a pressed emoji lifts onto one
                val bg = (tv.background as? PanelTileDrawable)?.takeIf { it.theme == t }
                    ?: PanelTileDrawable(t, dp, t.letterKey, insetX = 3f * dp, onlyWhenPressed = true).also { tv.background = it }
                bg.held = false
                tv.setOnTouchListener { _, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> bg.held = true
                        MotionEvent.ACTION_UP -> { bg.held = false; remember(e); onEmoji?.invoke(e) }
                        MotionEvent.ACTION_CANCEL -> bg.held = false
                    }
                    true
                }
                return tv
            }
            tv.setBackgroundColor(0)
            tv.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> v.setBackgroundColor(t.accent)
                    MotionEvent.ACTION_UP -> { v.setBackgroundColor(0); remember(e); onEmoji?.invoke(e) }
                    MotionEvent.ACTION_CANCEL -> v.setBackgroundColor(0)
                }
                true
            }
            return tv
        }
    }

    companion object {
        const val PREF_RECENT = "emoji_recent"
        val CATEGORIES: List<Pair<String, String>> = listOf(
            "🕒" to "",
            "☺" to "😀 😃 😄 😁 😆 😅 😂 🤣 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😗 😙 😚 😋 😛 😝 😜 🤪 🤨 🧐 🤓 😎 🥳 😏 😒 😞 😔 😟 😕 🙁 ☹️ 😣 😖 😫 😩 🥺 😢 😭 😤 😠 😡 🤬 🤯 😳 🥵 🥶 😱 😨 😰 😥 😓 🤗 🤔 🤭 🤫 🤥 😶 😐 😑 😬 🙄 😯 😦 😧 😮 😲 🥱 😴 🤤 😪 😵 🤐 🥴 🤢 🤮 🤧 😷 🤒 🤕 🤑 🤠 😈 👿 👹 👺 🤡 💩 👻 💀 👽 🤖 🎃 😺 😸 😹 😻 😼 😽 🙀 😿 😾",
            "👍" to "👋 🤚 🖐️ ✋ 🖖 👌 🤌 🤏 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ 👍 👎 ✊ 👊 🤛 🤜 👏 🙌 👐 🤲 🤝 🙏 ✍️ 💅 💪 🦵 🦶 👂 👃 🧠 👀 👁️ 👅 👄 💋 👶 🧒 👦 👧 🧑 👱 👨 🧔 👩 🧓 👴 👵 🙍 🙎 🙅 🙆 💁 🙋 🙇 🤦 🤷 👮 🕵️ 💂 👷 🤴 👸 👳 👲 🧕 🤵 👰 🤰 🤱 👼 🎅 🤶 🦸 🦹 🧙 🧚 🧛 🧜 🧝 🧞 🧟 💆 💇 🚶 🏃 💃 🕺 👯 🧖 🧗 🤺 🏇 ⛷️ 🏂 🏌️ 🏄 🚣 🏊 ⛹️ 🏋️ 🚴 🚵 🤸 🤼 🤽 🤾 🤹 🧘 👪 💑 💏",
            "❤" to "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❣️ 💕 💞 💓 💗 💖 💘 💝 💟 ☮️ ✝️ ☪️ 🕉️ ☸️ ✡️ 🔯 🕎 ☯️ ☦️ 🛐 ⛎ ♈ ♉ ♊ ♋ ♌ ♍ ♎ ♏ ♐ ♑ ♒ ♓ 🆔 ⚛️ ✴️ 🆚 💮 🉐 ㊙️ ㊗️ 🅰️ 🅱️ 🆎 🆑 🅾️ 🆘 ❌ ⭕ 🛑 ⛔ 📛 🚫 💯 💢 ♨️ 🚷 🚯 🚳 🚱 🔞 📵 🚭 ❗ ❕ ❓ ❔ ‼️ ⁉️ 🔅 🔆 ⚠️ 🚸 🔱 ⚜️ 🔰 ♻️ ✅ 💹 ❇️ ✳️ ❎ 🌐 💠 Ⓜ️ 🌀 💤 🏧 🚾 ♿ 🅿️ 🚹 🚺 🚼 🚻 🚮 🎦 📶 🈁 🔣 ℹ️ 🔤 🔡 🔠 🆖 🆗 🆙 🆒 🆕 🆓 0️⃣ 1️⃣ 2️⃣ 3️⃣ 4️⃣ 5️⃣ 6️⃣ 7️⃣ 8️⃣ 9️⃣ 🔟 🔢 #️⃣ *️⃣ ▶️ ⏸️ ⏯️ ⏹️ ⏺️ ⏭️ ⏮️ ⏩ ⏪ 🔀 🔁 🔂 ◀️ 🔼 🔽 ➡️ ⬅️ ⬆️ ⬇️ ↗️ ↘️ ↙️ ↖️ ↕️ ↔️ ↪️ ↩️ ⤴️ ⤵️ ➕ ➖ ➗ ✖️ ♾️ 💲 💱 ™️ ©️ ®️ ✔️ ☑️ 🔘 🔴 🟠 🟡 🟢 🔵 🟣 ⚫ ⚪ 🟥 🟧 🟨 🟩 🟦 🟪 ⬛ ⬜",
            "🐶" to "🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐽 🐸 🐵 🙈 🙉 🙊 🐒 🐔 🐧 🐦 🐤 🐣 🐥 🦆 🦅 🦉 🦇 🐺 🐗 🐴 🦄 🐝 🐛 🦋 🐌 🐞 🐜 🦟 🦗 🕷️ 🦂 🐢 🐍 🦎 🦖 🦕 🐙 🦑 🦐 🦞 🦀 🐡 🐠 🐟 🐬 🐳 🐋 🦈 🐊 🐅 🐆 🦓 🦍 🦧 🐘 🦛 🦏 🐪 🐫 🦒 🦘 🐃 🐂 🐄 🐎 🐖 🐏 🐑 🦙 🐐 🦌 🐕 🐩 🦮 🐈 🐓 🦃 🦚 🦜 🦢 🦩 🕊️ 🐇 🦝 🦨 🦡 🦦 🦥 🐁 🐀 🐿️ 🦔 🌵 🎄 🌲 🌳 🌴 🌱 🌿 ☘️ 🍀 🎍 🎋 🍃 🍂 🍁 🍄 🐚 🌾 💐 🌷 🌹 🥀 🌺 🌸 🌼 🌻 🌞 🌝 🌛 🌜 🌚 🌕 🌖 🌗 🌘 🌑 🌒 🌓 🌔 🌙 🌎 🌍 🌏 🪐 💫 ⭐ 🌟 ✨ ⚡ ☄️ 💥 🔥 🌪️ 🌈 ☀️ 🌤️ ⛅ 🌥️ ☁️ 🌦️ 🌧️ ⛈️ 🌩️ 🌨️ ❄️ ☃️ ⛄ 🌬️ 💨 💧 💦 ☔ ☂️ 🌊 🌫️",
            "🍔" to "🍏 🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🍈 🍒 🍑 🥭 🍍 🥥 🥝 🍅 🍆 🥑 🥦 🥬 🥒 🌶️ 🌽 🥕 🧄 🧅 🥔 🍠 🥐 🥯 🍞 🥖 🥨 🧀 🥚 🍳 🧈 🥞 🧇 🥓 🥩 🍗 🍖 🦴 🌭 🍔 🍟 🍕 🥪 🥙 🧆 🌮 🌯 🥗 🥘 🥫 🍝 🍜 🍲 🍛 🍣 🍱 🥟 🦪 🍤 🍙 🍚 🍘 🍥 🥠 🥮 🍢 🍡 🍧 🍨 🍦 🥧 🧁 🍰 🎂 🍮 🍭 🍬 🍫 🍿 🍩 🍪 🌰 🥜 🍯 🥛 🍼 ☕ 🍵 🧃 🥤 🍶 🍺 🍻 🥂 🍷 🥃 🍸 🍹 🧉 🍾 🧊 🥄 🍴 🍽️ 🥣 🥡 🥢 🧂",
            "⚽" to "⚽ 🏀 🏈 ⚾ 🥎 🎾 🏐 🏉 🥏 🎱 🪀 🏓 🏸 🏒 🏑 🥍 🏏 🥅 ⛳ 🪁 🏹 🎣 🤿 🥊 🥋 🎽 🛹 🛷 ⛸️ 🥌 🎿 🏆 🥇 🥈 🥉 🏅 🎖️ 🏵️ 🎗️ 🎫 🎟️ 🎪 🤹 🎭 🩰 🎨 🎬 🎤 🎧 🎼 🎹 🥁 🎷 🎺 🎸 🪕 🎻 🎲 ♟️ 🎯 🎳 🎮 🎰 🧩",
            "🚗" to "🚗 🚕 🚙 🚌 🚎 🏎️ 🚓 🚑 🚒 🚐 🚚 🚛 🚜 🦯 🦽 🦼 🛴 🚲 🛵 🏍️ 🛺 🚨 🚔 🚍 🚘 🚖 🚡 🚠 🚟 🚃 🚋 🚞 🚝 🚄 🚅 🚈 🚂 🚆 🚇 🚊 🚉 ✈️ 🛫 🛬 🛩️ 💺 🛰️ 🚀 🛸 🚁 🛶 ⛵ 🚤 🛥️ 🛳️ ⛴️ 🚢 ⚓ ⛽ 🚧 🚦 🚥 🚏 🗺️ 🗿 🗽 🗼 🏰 🏯 🏟️ 🎡 🎢 🎠 ⛲ ⛱️ 🏖️ 🏝️ 🏜️ 🌋 ⛰️ 🏔️ 🗻 🏕️ ⛺ 🏠 🏡 🏘️ 🏚️ 🏗️ 🏭 🏢 🏬 🏣 🏤 🏥 🏦 🏨 🏪 🏫 🏩 💒 🏛️ ⛪ 🕌 🕍 🛕 🕋 ⛩️ 🛤️ 🛣️ 🗾 🎑 🏞️ 🌅 🌄 🌠 🎇 🎆 🌇 🌆 🏙️ 🌃 🌌 🌉 🌁",
            "💡" to "⌚ 📱 📲 💻 ⌨️ 🖥️ 🖨️ 🖱️ 🖲️ 🕹️ 🗜️ 💽 💾 💿 📀 📼 📷 📸 📹 🎥 📽️ 🎞️ 📞 ☎️ 📟 📠 📺 📻 🎙️ 🎚️ 🎛️ 🧭 ⏱️ ⏲️ ⏰ 🕰️ ⌛ ⏳ 📡 🔋 🔌 💡 🔦 🕯️ 🪔 🧯 🛢️ 💸 💵 💴 💶 💷 💰 💳 💎 ⚖️ 🧰 🔧 🔨 ⚒️ 🛠️ ⛏️ 🔩 ⚙️ 🧱 ⛓️ 🧲 🔫 💣 🧨 🪓 🔪 🗡️ ⚔️ 🛡️ 🚬 ⚰️ ⚱️ 🏺 🔮 📿 🧿 💈 ⚗️ 🔭 🔬 🕳️ 🩹 🩺 💊 💉 🩸 🧬 🦠 🧫 🧪 🌡️ 🧹 🧺 🧻 🚽 🚰 🚿 🛁 🛀 🧼 🪒 🧽 🧴 🛎️ 🔑 🗝️ 🚪 🪑 🛋️ 🛏️ 🛌 🧸 🖼️ 🛍️ 🛒 🎁 🎈 🎏 🎀 🎊 🎉 🎎 🏮 🎐 🧧 ✉️ 📩 📨 📧 💌 📥 📤 📦 🏷️ 📪 📫 📬 📭 📮 📯 📜 📃 📄 📑 🧾 📊 📈 📉 🗒️ 🗓️ 📆 📅 🗑️ 📇 🗃️ 🗳️ 🗄️ 📋 📁 📂 🗂️ 🗞️ 📰 📓 📔 📒 📕 📗 📘 📙 📚 📖 🔖 🧷 🔗 📎 🖇️ 📐 📏 🧮 📌 📍 ✂️ 🖊️ 🖋️ ✒️ 🖌️ 🖍️ 📝 ✏️ 🔍 🔎 🔏 🔐 🔒 🔓",
        )
    }
}
