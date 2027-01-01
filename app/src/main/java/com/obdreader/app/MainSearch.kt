package com.obdreader.app

import android.graphics.Rect
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
import com.obdreader.app.obd.SettingsSearch
import com.obdreader.app.obd.SettingsSearch.Choice
import com.obdreader.app.obd.SettingsSearch.Entry
import com.obdreader.app.ui.AppIcons
import com.obdreader.app.ui.SearchScreen
import com.obdreader.app.ui.outlineFound
import com.obdreader.app.ui.themeColor

// The search on Diagnostics: the magnifier beside the title opens it, over the page. What can be
// found is made from the rows on the page each time it opens, so it always matches them.
// Matching is in obd/SettingsSearch.kt and the screen itself in ui/SearchScreen.kt.

/** The search while it's open. */
internal class OpenSearch(val view: SearchScreen, val onBack: OnBackPressedCallback, val keyboardMode: Int)

/** Everything on Diagnostics that can be found, from the page as it is now. Rows this phone doesn't show are left out. */
private fun MainActivity.searchEntries(): List<Entry> = buildList {
    for ((id, item) in SettingsSearch.PAGE) {
        if (pageItem(id)?.visibility == View.VISIBLE) add(Entry(id, item.name, item.words, getString(R.string.search_page)))
    }
    for ((section, row) in settingRows) {
        if (row.visibility != View.VISIBLE) continue
        val id = resources.getResourceEntryName(row.id)
        val known = SettingsSearch.ROWS[id]
        val entry = Entry(id, rowTitle(row) ?: continue, known?.words.orEmpty(), section, rowNote(row))
        add(entry)
        for (c in known?.choices.orEmpty() + moreChoices(id)) add(Entry(id, c.name, c.words, section, parent = entry))
    }
}

/** The choices of menus that depend on the car, or are listed elsewhere in the app. */
private fun MainActivity.moreChoices(id: String): List<Choice> = when (id) {
    "slotsRow" -> readoutChoices.map { Choice(it.label, SettingsSearch.readingWords(it.label)) }
    "appIconRow" -> AppIcons.ALL.map { Choice(it.name, "icon colour color") }
    "helpRow" -> HELP_TOPICS.mapIndexed { i, (title, _) -> Choice(getString(title), SettingsSearch.HELP_WORDS.getOrElse(i) { "" }) }
    else -> emptyList()
}

private fun MainActivity.pageItem(id: String): View? = when (id) {
    "readDtcButton" -> findViewById(R.id.readDtcButton)
    "vinDecal" -> findViewById(R.id.vinDecal)
    "vinEnter" -> findViewById(R.id.vinEnter)
    "batteryCard" -> findViewById(R.id.batteryCard)
    "batteryWatchSwitch" -> findViewById(R.id.batteryWatchSwitch)
    else -> null
}

private fun MainActivity.rowOf(id: String): View? = settingRows.firstOrNull { resources.getResourceEntryName(it.second.id) == id }?.second

private fun views(v: View): Sequence<View> = sequence {
    yield(v)
    if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
}

/** The rows' current values, on the right: their ids in the layout. */
private val VALUES = setOf(
    R.id.carSetting, R.id.marketSetting, R.id.protocolSetting, R.id.slotsSetting, R.id.unitsSetting,
    R.id.widgetSetting, R.id.autoSetting, R.id.appIconSetting, R.id.fullLayoutSetting, R.id.limitsSetting,
)

/** A row's help text: what's written under its name. */
private fun rowNote(row: View): String = views(row).filterIsInstance<TextView>().drop(1)
    .firstOrNull { it !is Button && it.id !in VALUES && it.id != R.id.logText && it.id != R.id.logToggle && it.id != R.id.carExpect && it.visibility == View.VISIBLE && it.text.isNotBlank() }
    ?.text?.toString().orEmpty()

/** What a result shows at its end, read from the row itself. */
private fun MainActivity.searchNow(e: Entry): SearchScreen.Now {
    if (e.id in SettingsSearch.PAGE) return SearchScreen.Now(on = (pageItem(e.id) as? CompoundButton)?.isChecked)
    val row = rowOf(e.id) ?: return SearchScreen.Now()
    val value = views(row).firstOrNull { it.id in VALUES }.let { (it as? TextView)?.text?.toString().orEmpty() }
    if (e.parent != null) {
        // Units shows its three in one line ("km/h, °C, kPa"): each choice shows its own.
        val at = if (e.id == "unitsRow") SettingsSearch.ROWS["unitsRow"]!!.choices.indexOfFirst { it.name == e.name } else -1
        return SearchScreen.Now(value.split(", ").getOrNull(at).orEmpty())
    }
    return SearchScreen.Now(value, views(row).filterIsInstance<MaterialSwitch>().firstOrNull()?.isChecked)
}

// ---------- Opening and closing ----------

/** Opens the search. [again]: the screen was only drawn again (new units, a day or night style), so what was typed is still there. */
internal fun MainActivity.openSearch(again: String? = null) {
    if (search != null || isInPictureInPictureMode) return
    val view = SearchScreen(this, searchEntries(), ::searchNow)
    val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = closeSearch()
    }
    @Suppress("DEPRECATION")
    val open = OpenSearch(view, back, window.attributes.softInputMode)
    search = open
    onBackPressedDispatcher.addCallback(this, back)
    // Some styles have a glow behind the page: the same one here.
    val glow = findViewById<View>(R.id.root).background?.constantState?.newDrawable(resources)
    if (glow != null) view.background = LayerDrawable(arrayOf(ColorDrawable(themeColor(R.attr.obdBg)), glow))
    view.recent = SettingsSearch.recent(prefs.getString(SettingsSearch.PREF_RECENT, null))
    view.onClose = { closeSearch() }
    view.onScrolled = { keyboard(open, false) }
    view.onType = { keyboard(open, true) }
    view.onOpen = { openFound(it) }
    // The row on the page does the work, exactly as if it were tapped there.
    view.onSwitch = { e -> (pageItem(e.id) as? CompoundButton)?.toggle() ?: rowOf(e.id)?.performClick() }
    // How many, never what was typed.
    var found: Int? = -1
    view.onFound = { n -> if (n != found) { found = n; android.util.Log.i("OBD2Search", "found: ${n ?: "not looking"}") } }

    val root = findViewById<ViewGroup>(android.R.id.content)
    root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    root.getChildAt(0).visibility = View.INVISIBLE // so a screen reader stays on the search
    @Suppress("DEPRECATION") // before Android 11, this is what makes Android say how tall the keyboard is
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        view.setClear(bars.left, bars.top, bars.right, maxOf(bars.bottom, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom))
        insets
    }
    ViewCompat.requestApplyInsets(view)
    if (again != null) view.query = again
    view.draw()
    if (again == null) view.post { keyboard(open, true) } else view.requestFocus()
    android.util.Log.i("OBD2Search", "open")
}

/** Back to the Diagnostics page, as it was left. */
internal fun MainActivity.closeSearch() {
    findInSheet = null
    val open = search ?: return
    keyboard(open, false)
    search = null
    open.onBack.remove()
    (open.view.parent as? ViewGroup)?.removeView(open.view)
    window.setSoftInputMode(open.keyboardMode)
    if (full == null) findViewById<ViewGroup>(android.R.id.content).getChildAt(0).visibility = View.VISIBLE
    android.util.Log.i("OBD2Search", "closed")
}

private fun MainActivity.keyboard(open: OpenSearch, show: Boolean) {
    if (search !== open) return
    val keys = WindowInsetsControllerCompat(window, open.view.typing)
    if (show) { open.view.typing.requestFocus(); keys.show(WindowInsetsCompat.Type.ime()) }
    else { keys.hide(WindowInsetsCompat.Type.ime()); if (open.view.typing.hasFocus()) open.view.requestFocus() }
}

/** The floating window shows its own readings: the search waits behind it. */
internal fun MainActivity.searchInPictureInPicture(on: Boolean) {
    val open = search ?: return
    open.view.visibility = if (on) View.INVISIBLE else View.VISIBLE
    if (!on) findViewById<ViewGroup>(android.R.id.content).getChildAt(0).visibility = View.INVISIBLE
}

// ---------- Going to what was found ----------

/** A result was tapped: its menu opens over the search with the setting outlined, or the page scrolls to it if it lives there. */
private fun MainActivity.openFound(e: Entry) {
    val open = search ?: return
    prefs.edit().putString(SettingsSearch.PREF_RECENT, SettingsSearch.opened(prefs.getString(SettingsSearch.PREF_RECENT, null), e.id)).apply()
    open.view.recent = SettingsSearch.recent(prefs.getString(SettingsSearch.PREF_RECENT, null))
    keyboard(open, false)
    android.util.Log.i("OBD2Search", "to: ${e.id}")
    val onPage = pageItem(e.id)
    val row = rowOf(e.id)
    if (onPage != null) { closeSearch(); showOnPage(if (onPage is CompoundButton) onPage.parent as View else onPage); return }
    if (row == null) return
    if (row.id == R.id.logCard || views(row).any { it is MaterialSwitch }) { closeSearch(); showOnPage(row); return }
    findInSheet = e.name.takeIf { e.parent != null }
    row.performClick()
}

/** Scrolls Diagnostics to [target], opening the section it's in, and outlines it. */
private fun MainActivity.showOnPage(target: View) {
    val page = pageDiagnostics as? NestedScrollView ?: return
    val section = target.parent as? ViewGroup
    if (settingRows.any { it.second === target } && section?.visibility != View.VISIBLE) {
        // The section's header is just above its rows: opened the way a tap does, so it's remembered.
        val list = section?.parent as? ViewGroup
        list?.getChildAt(list.indexOfChild(section) - 1)?.performClick()
    }
    page.postDelayed({
        if (isDestroyed) return@postDelayed
        val at = Rect(0, 0, target.width, target.height)
        page.offsetDescendantRectToMyCoords(target, at)
        page.scrollTo(0, (at.centerY() - page.height / 2).coerceAtLeast(0))
        outlineFound(target)
        target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        android.util.Log.i("OBD2Search", "outlined on the page")
    }, SETTLE_MS)
}

/**
 * Called as each settings sheet opens. If a search result led here, the choice that was looked for
 * is brought into view and outlined. A choice one sheet further in (a reading, once a readout is
 * chosen) is outlined when that sheet opens.
 */
internal fun MainActivity.sheetShown(sheet: BottomSheetDialog) {
    val name = findInSheet ?: return
    val decor = sheet.window?.decorView ?: return
    decor.postDelayed({
        if (isDestroyed || !sheet.isShowing || findInSheet != name) return@postDelayed
        val all = views(decor).filter { it.isShown }
        val found = all.filterIsInstance<TextInputLayout>().firstOrNull { it.hint?.startsWith(name) == true }
            ?: all.filterIsInstance<TextView>().filter { it.text.startsWith(name) }.minByOrNull { it.text.length } ?: return@postDelayed
        findInSheet = null
        // The whole row or button it's in, not only its words; a heading together with its choices.
        val target = if (found is TextInputLayout) found else generateSequence(found) { it.parent as? View }.takeWhile { it !is NestedScrollView }.firstOrNull { it.isClickable } ?: found
        val group = (target.parent as? ViewGroup)?.let { it.getChildAt(it.indexOfChild(target) + 1) as? RadioGroup }
        generateSequence(target.parent as? View) { it.parent as? View }.firstOrNull { it is NestedScrollView }?.let { scroll ->
            val at = Rect(0, 0, target.width, target.height + (group?.height ?: 0))
            (scroll as NestedScrollView).offsetDescendantRectToMyCoords(target, at)
            scroll.scrollTo(0, (at.centerY() - scroll.height / 2).coerceAtLeast(0))
        }
        if (group != null) outlineFound(target, group) else outlineFound(target)
        target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        android.util.Log.i("OBD2Search", "outlined in the menu")
    }, SETTLE_MS)
}

/** Long enough for a sheet to slide up, or for a section's rows to be laid out. */
private const val SETTLE_MS = 350L
