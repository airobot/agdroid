package dev.agdroid.core

/** Подписи половин разделённой сессии, как в iOS `PaneView.label`: сторона, «остановлена», ◆ у панели с вопросом. */
object PaneSides {
    enum class Side { LEFT, RIGHT, TOP, BOTTOM }
    data class Label(val side: Side, val stopped: Boolean, val asking: Boolean)

    fun side(index: Int, axis: String?) =
        if (axis == "horizontal") (if (index == 0) Side.TOP else Side.BOTTOM) else (if (index == 0) Side.LEFT else Side.RIGHT)

    fun labels(s: CatalogSession): List<Label> = s.panes.mapIndexed { i, p ->
        Label(side(i, s.axis), p.held == true, p.held != true && p.identity.equals(s.status?.pane, ignoreCase = true))
    }

    /**
     * Панель в [step] шагах от показанной [shown] — куда ведёт свайп вбок (iOS `PaneView.switchPane`, #1324): 1 — правая
     * или нижняя, -1 — левая или верхняя. null — за краем или панель не открыть (остановлена, нет адреса).
     */
    fun beside(s: CatalogSession, shown: String, step: Int): String? {
        val i = s.panes.indexOfFirst { it.identity == shown }
        val p = s.panes.getOrNull(i + step)?.takeIf { i >= 0 && it.held != true && it.endpoint != null } ?: return null
        return p.identity
    }
}
