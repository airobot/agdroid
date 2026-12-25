package dev.agdroid.core

/** Строки списка сессий для экрана (docs/protocol/01 §2.11). */
sealed interface SessionRow {
    enum class Kind { NEEDS_YOU, WINDOW, WORKSPACE, SNOOZED }
    /** У заголовка окна [key] — id окна, [worst] — худший статус его сессий (iOS SessionsView `WindowHeader`). */
    data class Header(val title: String, val kind: Kind = Kind.WORKSPACE, val tint: String? = null,
                      val key: String? = null, val worst: CatalogStatus? = null) : SessionRow
    /**
     * [parentName] показывается перед именем у строки, стоящей отдельно от родителя («Ждут вас», фильтр Flagged);
     * [companionOf] — имя родителя компаньона, где бы родитель ни стоял (iOS `SessionList.Row.companionOf`).
     * [place] — где сессия в «Ждут вас»: окно (если окон несколько) и папка через « · », как в списке внимания мака.
     */
    data class Item(
        val session: CatalogSession, val workspace: String, val window: String, val indent: Int,
        val parentName: String? = null, val companionOf: String? = null, val place: String? = null,
        /** Усыплена (своим snooze или родителя); [RowSnooze.held] — мак держит её уведомления. */
        val snooze: RowSnooze? = null,
        /** Раздел, в который попала строка: отличает «Ждут вас» от корневых сессий без заголовка папки. */
        val section: Kind? = null,
    ) : SessionRow
}

object SessionList {
    /**
     * [now] — секунды Unix: snooze с прошедшим сроком уже не действует. Усыплённые уходят из дерева и «Ждут вас»
     * в раздел «Усыплённые» в конце, ближайшие к возврату первыми (iOS `SessionList.build`, `SnoozeVisibility`).
     */
    fun build(windows: List<Pair<MacFeed.Window, CatalogSnapshot>>, now: Double = System.currentTimeMillis() / 1000.0): List<SessionRow> {
        val rows = mutableListOf<SessionRow>()
        val snoozes = windows.associate { (win, snap) -> win.id to SnoozeVisibility(snap, now) }
        // iOS SessionList.build (#1273): «окно · папка · родитель › сессия», каждая часть — только когда она есть
        val needs = windows.flatMap { (win, snap) ->
            val names = snap.workspaces.flatMap { it.sessions }.associate { it.id.uppercase() to it.name }
            snap.workspaces.sortedBy { if (it.root == true) 0 else 1 }.flatMap { w ->
                val place = listOfNotNull(win.name.takeIf { windows.size > 1 && it.isNotBlank() }, w.name.takeIf { w.root != true && it.isNotBlank() })
                    .joinToString(" · ").ifEmpty { null }
                w.sessions.filter { it.needsYou && !snoozes.getValue(win.id).holdsDelivery(it.id) }
                    .map { SessionRow.Item(it, w.name, win.id, 0, it.parent?.let { p -> names[p.uppercase()] }, place = place, snooze = snoozes.getValue(win.id).of(it.id), section = SessionRow.Kind.NEEDS_YOU) }
            }
        }
        if (needs.isNotEmpty()) { rows += SessionRow.Header("", SessionRow.Kind.NEEDS_YOU); rows += needs }
        val manyWindows = windows.size > 1
        for ((win, snap) in windows) {
            val names = snap.workspaces.flatMap { it.sessions }.associate { it.id.uppercase() to it.name }
            val snooze = snoozes.getValue(win.id)
            fun item(s: CatalogSession, w: CatalogWorkspace, indent: Int) =
                SessionRow.Item(s, w.name, win.id, indent, companionOf = s.parent?.let { names[it.uppercase()] }, snooze = snooze.of(s.id), section = SessionRow.Kind.WORKSPACE)
            if (manyWindows) rows += SessionRow.Header(win.name, SessionRow.Kind.WINDOW, key = win.id, worst = worst(listOf(snap), now))
            val ordered = snap.workspaces.sortedBy { if (it.root == true) 0 else 1 }
            for (w0 in ordered) {
                val w = w0.copy(sessions = w0.sessions.filter { !snooze.isHidden(it.id) })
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
        val snoozed = windows.flatMap { (win, snap) ->
            val names = snap.workspaces.flatMap { it.sessions }.associate { it.id.uppercase() to it.name }
            snap.workspaces.flatMap { w ->
                w.sessions.mapNotNull { s ->
                    snoozes.getValue(win.id).of(s.id)?.let { SessionRow.Item(s, w.name, win.id, 0, s.parent?.let { p -> names[p.uppercase()] }, snooze = it, section = SessionRow.Kind.SNOOZED) }
                }
            }
        }.sortedBy { it.snooze!!.returns }
        if (snoozed.isNotEmpty()) { rows += SessionRow.Header(snoozed.size.toString(), SessionRow.Kind.SNOOZED); rows += snoozed }
        return rows
    }

    /** Худший статус среди всех сессий, для строки хоста (iOS `SessionList.worst`); усыплённая, чьи уведомления мак держит, не в счёт. */
    fun worst(windows: List<CatalogSnapshot>, now: Double = System.currentTimeMillis() / 1000.0): CatalogStatus? =
        windows.flatMap { s -> val v = SnoozeVisibility(s, now); s.workspaces.flatMap { it.sessions }.filter { !v.holdsDelivery(it.id) } }
            .filter { it.isLive }.mapNotNull { it.status }.filter { it.rank < 3 }.minByOrNull { it.rank }
}
