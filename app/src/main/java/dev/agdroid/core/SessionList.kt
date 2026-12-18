package dev.agdroid.core

/** Строки списка сессий для экрана (docs/protocol/01 §2.11). */
sealed interface SessionRow {
    enum class Kind { NEEDS_YOU, WINDOW, WORKSPACE }
    data class Header(val title: String, val kind: Kind = Kind.WORKSPACE, val tint: String? = null) : SessionRow
    /**
     * [parentName] показывается перед именем у строки, стоящей отдельно от родителя («Ждут вас», фильтр Flagged);
     * [companionOf] — имя родителя компаньона, где бы родитель ни стоял (iOS `SessionList.Row.companionOf`).
     * [place] — где сессия в «Ждут вас»: окно (если окон несколько) и папка через « · », как в списке внимания мака.
     */
    data class Item(
        val session: CatalogSession, val workspace: String, val window: String, val indent: Int,
        val parentName: String? = null, val companionOf: String? = null, val place: String? = null,
    ) : SessionRow
}

object SessionList {
    fun build(windows: List<Pair<MacFeed.Window, CatalogSnapshot>>): List<SessionRow> {
        val rows = mutableListOf<SessionRow>()
        // iOS SessionList.build (#1273): «окно · папка · родитель › сессия», каждая часть — только когда она есть
        val needs = windows.flatMap { (win, snap) ->
            val names = snap.workspaces.flatMap { it.sessions }.associate { it.id.uppercase() to it.name }
            snap.workspaces.sortedBy { if (it.root == true) 0 else 1 }.flatMap { w ->
                val place = listOfNotNull(win.name.takeIf { windows.size > 1 && it.isNotBlank() }, w.name.takeIf { w.root != true && it.isNotBlank() })
                    .joinToString(" · ").ifEmpty { null }
                w.sessions.filter { it.needsYou }.map { SessionRow.Item(it, w.name, win.id, 0, it.parent?.let { p -> names[p.uppercase()] }, place = place) }
            }
        }
        if (needs.isNotEmpty()) { rows += SessionRow.Header("", SessionRow.Kind.NEEDS_YOU); rows += needs }
        val manyWindows = windows.size > 1
        for ((win, snap) in windows) {
            val names = snap.workspaces.flatMap { it.sessions }.associate { it.id.uppercase() to it.name }
            fun item(s: CatalogSession, w: CatalogWorkspace, indent: Int) =
                SessionRow.Item(s, w.name, win.id, indent, companionOf = s.parent?.let { names[it.uppercase()] })
            if (manyWindows) rows += SessionRow.Header(win.name, SessionRow.Kind.WINDOW)
            val ordered = snap.workspaces.sortedBy { if (it.root == true) 0 else 1 }
            for (w in ordered) {
                if (w.sessions.isEmpty()) continue
                if (w.root != true) rows += SessionRow.Header(w.name, SessionRow.Kind.WORKSPACE, w.tint?.takeIf { it.isNotBlank() })
                val ids = w.sessions.map { it.id.uppercase() }.toSet()
                val children = w.sessions.filter { it.parent != null && it.parent.uppercase() in ids }.groupBy { it.parent!!.uppercase() }
                for (s in w.sessions) {
                    if (s.parent != null && s.parent.uppercase() in ids) continue
                    rows += item(s, w, 0)
                    children[s.id.uppercase()]?.forEach { rows += item(it, w, 1) }
                }
            }
        }
        return rows
    }

    /** Худший статус среди всех сессий: для значка хоста. */
    fun worstRank(windows: List<CatalogSnapshot>) =
        windows.flatMap { s -> s.workspaces.flatMap { it.sessions } }.filter { it.isLive }.minOfOrNull { it.rank } ?: 3
}
