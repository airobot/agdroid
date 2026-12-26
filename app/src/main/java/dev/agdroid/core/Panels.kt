package dev.agdroid.core

/**
 * Док панелей под списком сессий (iOS SidebarPanels и SidebarPanelDock, #1372): вкладка на каждое окно мака с панелью,
 * в порядке окон мака. Панель, которую мак отдать не может, остаётся вкладкой с его причиной вместо страницы.
 */
object Panels {
    data class Tab(val window: String, val name: String, val panel: CatalogPanel)

    /** Доля высоты списка, выше которой страница не растёт, как у колонки мака (`SidebarPanel.maxShare`). */
    const val MAX_SHARE = 0.4f

    fun tabs(windows: List<Pair<MacFeed.Window, CatalogSnapshot>>): List<Tab> =
        windows.mapNotNull { (w, snap) -> snap.panel?.let { Tab(w.id, w.name.ifBlank { it.title }, it) } }

    /**
     * Выбранная на телефоне вкладка, а пока у её окна панели нет — первая. Выбранное окно, чей первый каталог ещё не пришёл,
     * не показывает ничего, чтобы страница другого окна не запускалась зря.
     */
    fun shown(tabs: List<Tab>, chosen: String?, pending: Set<String>): Tab? {
        if (chosen == null) return tabs.firstOrNull()
        tabs.firstOrNull { it.window.equals(chosen, ignoreCase = true) }?.let { return it }
        return if (pending.any { it.equals(chosen, ignoreCase = true) }) null else tabs.firstOrNull()
    }

    /**
     * Отказы мака, которые получает только панель телефона (`HtmlBridgeError.phoneMessages`): кнопка `data-agterm` сама
     * ничего не скажет, поэтому причину показываем поверх страницы.
     */
    val phoneRefusals = setOf(
        "On the phone, a panel's session command must name a session by its id: the one selected on the Mac is not shown here",
        "On the phone, a panel's surface command must name a surface by its id from tree: the active one on the Mac is not shown here",
        "On the phone, a panel's command must name a workspace by its id: the current one on the Mac is not shown here",
        "On the phone, a panel's command must name a window where it reads one, window.* as the target and most others as window: the frontmost one on the Mac is not shown here",
        "On the phone, a panel must name what to reopen by its Recent Closed id: the last one closed on the Mac is not shown here",
        "On the phone, a panel cannot step to another session or workspace: the current one on the Mac is not shown here",
    )

    /** Сколько держится отказ поверх страницы (`PageSession.refusalTime`). */
    const val REFUSAL_MS = 6_000L

    /**
     * Поля панели не берут клавиатуру, как на маке (`HtmlPhonePage.textGuardScript`): поле теряет фокус раньше, чем
     * поднимется клавиатура, вставка и перетаскивание никуда не попадают.
     */
    const val TEXT_GUARD = """(() => {
  const typed = 'input:not([type=button]):not([type=submit]):not([type=reset]):not([type=checkbox])' +
    ':not([type=radio]):not([type=range]):not([type=color]):not([type=file]):not([type=image]), textarea';
  const editable = (node) => node instanceof Element && (node.isContentEditable || node.matches(typed));
  const dropFocus = (event) => {
    const target = event.composedPath()[0];
    if (editable(target)) {
      target.blur();
      queueMicrotask(() => { if (document.activeElement === target) target.blur(); });
    }
  };
  window.addEventListener('focusin', dropFocus, true);
  window.addEventListener('focus', dropFocus, true);
  for (const kind of ['paste', 'drop', 'beforeinput']) {
    window.addEventListener(kind, (event) => { if (event.composedPath().some(editable)) event.preventDefault(); }, true);
  }
})();"""
}
