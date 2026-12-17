package dev.agdroid.core

/** Строки списка сессий для экрана (docs/protocol/01 §2.11). */
sealed interface SessionRow {
    enum class Kind { NEEDS_YOU, WINDOW, WORKSPACE }
    data class Header(val title: String, val kind: Kind = Kind.WORKSPACE, val tint: String? = null) : SessionRow
    /** [parentName] — у компаньона имя родителя («родитель › компаньон» в разделе «Ждут вас»). */
    data class Item(val session: CatalogSession, val workspace: String, val window: String, val indent: Int, val parentName: String? = null) : SessionRow
}

object SessionList {
    fun build(windows: List<Pair<MacFeed.Window, CatalogSnapshot>>): List<SessionRow> {
        val rows = mutableListOf<SessionRow>()
        val needs = windows.flatMap { (win, snap) ->
            snap.workspaces.flatMap { w ->
                val names = w.sessions.associate { it.id.uppercase() to it.name }
                w.sessions.filter { it.needsYou }.map { SessionRow.Item(it, w.name, win.id, 0, it.parent?.let { p -> names[p.uppercase()] }) }
            }
        }
        if (needs.isNotEmpty()) { rows += SessionRow.Header("", SessionRow.Kind.NEEDS_YOU); rows += needs }
        val manyWindows = windows.size > 1
        for ((win, snap) in windows) {
            if (manyWindows) rows += SessionRow.Header(win.name, SessionRow.Kind.WINDOW)
            val ordered = snap.workspaces.sortedBy { if (it.root == true) 0 else 1 }
            for (w in ordered) {
                if (w.sessions.isEmpty()) continue
                if (w.root != true) rows += SessionRow.Header(w.name, SessionRow.Kind.WORKSPACE, w.tint?.takeIf { it.isNotBlank() })
                val ids = w.sessions.map { it.id.uppercase() }.toSet()
                val children = w.sessions.filter { it.parent != null && it.parent.uppercase() in ids }.groupBy { it.parent!!.uppercase() }
                for (s in w.sessions) {
                    if (s.parent != null && s.parent.uppercase() in ids) continue
                    rows += SessionRow.Item(s, w.name, win.id, 0)
                    children[s.id.uppercase()]?.forEach { rows += SessionRow.Item(it, w.name, win.id, 1) }
                }
            }
        }
        return rows
    }

    /** Худший статус среди всех сессий: для значка хоста. */
    fun worstRank(windows: List<CatalogSnapshot>) =
        windows.flatMap { s -> s.workspaces.flatMap { it.sessions } }.filter { it.isLive }.minOfOrNull { it.rank } ?: 3
}
