package dev.agdroid.core

import dev.agdroid.R
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Что было в папке, когда её читали; пути — от её корня (agtermCore `FileTreeListing`). */
@Serializable
data class FileListing(
    val entries: List<Entry> = emptyList(),
    val branch: String? = null,
    val base: Base? = null,
    /** Без git папка читается по уровням: известны только открытые. */
    val isGit: Boolean = true,
    /** Чего в списке не хватает. */
    val note: String? = null,
) {
    /** С чем сравнивают: где ветка отошла от главной; без [main] — последний коммит, без [commit] — коммитов ещё нет. */
    @Serializable data class Base(val commit: String? = null, val main: String? = null)

    @Serializable enum class Mark(val letter: String) {
        @SerialName("M") MODIFIED("M"), @SerialName("A") ADDED("A"), @SerialName("D") DELETED("D"),
        @SerialName("R") RENAMED("R"), @SerialName("U") UNTRACKED("U"), @SerialName("!") CONFLICT("!")
    }

    /** REPOSITORY — отдельный репозиторий внутри: одна строка, внутрь не читают. */
    @Serializable enum class Kind { @SerialName("file") FILE, @SerialName("folder") FOLDER, @SerialName("repository") REPOSITORY }

    @Serializable data class Entry(
        val path: String, val kind: Kind = Kind.FILE, val mark: Mark? = null,
        /** Прежний путь переименованного файла. */
        val from: String? = null,
        val isIgnored: Boolean = false,
    ) {
        /** Почему показывать нечего; null — файл на диске. */
        val refusal: UiText? get() = when {
            kind == Kind.REPOSITORY -> UiText.of(R.string.files_repository)
            mark == Mark.DELETED -> UiText.of(R.string.files_gone)
            else -> null
        }
    }

    @Serializable data class Worktree(val path: String, val branch: String? = null, val isMain: Boolean = false)
}

/**
 * Дерево страницы файлов: список под открытыми папками, фильтр и выбранная строка (agtermCore `FileTree`).
 * Неизменяемое: каждое действие даёт новое.
 */
class FileTree private constructor(
    private val nodes: Nodes,
    val open: Set<String>,
    val filter: String,
    /** Папка, содержимое которой показано отдельно; пусто — вся. */
    val base: String,
    val selected: String?,
) {
    constructor() : this(Nodes(FileListing()), emptySet(), "", "", null)

    data class Row(val path: String, val depth: Int, val kind: FileListing.Kind, val isOpen: Boolean, val mark: FileListing.Mark?,
                   /** Где-то внутри папки есть файл с пометкой. */
                   val holdsMark: Boolean, val isIgnored: Boolean) {
        val name get() = shown(path.substringAfterLast('/'))
    }

    /** Список, разложенный по папкам: большой строится долго, поэтому отдельно от дерева. */
    class Nodes(listing: FileListing) {
        internal val children: Map<String, List<FileListing.Entry>>
        internal val marked: Set<String>
        internal val files: List<FileListing.Entry>
        internal val isGit = listing.isGit

        init {
            val folders = HashSet<String>(); val marks = HashSet<String>(); val live = HashSet<String>()
            for (e in listing.entries) {
                // дальше вверх папки уже записаны
                for (f in parents(e.path)) if (!folders.add(f)) break
                if (e.kind == FileListing.Kind.FOLDER) folders += e.path
                if (e.mark != null) for (f in parents(e.path)) if (!marks.add(f)) break
                if (e.mark != FileListing.Mark.DELETED) {
                    if (e.kind == FileListing.Kind.FOLDER) live += e.path
                    for (f in parents(e.path)) if (!live.add(f)) break
                }
            }
            // файл, заменённый папкой, или наоборот, git называет с обеих сторон: остаётся то, что на диске
            val clashes = listing.entries.filter { it.kind != FileListing.Kind.FOLDER && it.mark != FileListing.Mark.DELETED && it.path in folders }.mapTo(HashSet()) { it.path }
            val children = HashMap<String, MutableList<FileListing.Entry>>(); val files = ArrayList<FileListing.Entry>()
            fun add(e: FileListing.Entry) { children.getOrPut(parent(e.path)) { ArrayList() } += e }
            for (e in listing.entries) {
                if (e.kind == FileListing.Kind.FOLDER || e.mark == FileListing.Mark.DELETED && e.path in folders) continue
                if (clashes.isNotEmpty() && parents(e.path).any { it in clashes }) continue
                add(e); files += e
            }
            val ignored = listing.entries.filter { it.kind == FileListing.Kind.FOLDER && it.isIgnored }.mapTo(HashSet()) { it.path }
            for (f in folders) if (f !in clashes) add(FileListing.Entry(f, FileListing.Kind.FOLDER, FileListing.Mark.DELETED.takeIf { f !in live }, isIgnored = f in ignored))
            this.children = children.mapValues { (_, list) ->
                list.map { Triple(it.kind == FileListing.Kind.FILE, it.path.lowercase(), it) }
                    .sortedWith(compareBy({ it.first }, { it.second }, { it.third.path })).map { it.third }
            }
            marked = marks
            this.files = files
        }

        fun entry(path: String) = children[parent(path)]?.firstOrNull { it.path == path }
    }

    /** Сколько файлов нашёл фильтр, на один больше [MAX_MATCHES], если дальше не искали; null — фильтра нет. */
    val matches: Int? get() = shown.first
    val rows: List<Row> get() = shown.second

    // действие проходит через несколько деревьев, а строки нужны последнему
    private val shown: Pair<Int?, List<Row>> by lazy {
        var found: Int? = null
        var kept: Set<String>? = null
        if (filter.isNotEmpty()) {
            val inside = if (base.isEmpty()) "" else "$base/"
            val paths = HashSet<String>()
            var n = 0
            for (e in nodes.files) {
                if (!e.path.startsWith(inside) || e.path.indexOf(filter, inside.length, ignoreCase = true) < 0) continue
                if (++n > MAX_MATCHES) break
                paths += e.path; paths += parents(e.path)
            }
            found = n; kept = paths
        }
        found to buildList {
            fun walk(folder: String, depth: Int) {
                for (e in nodes.children[folder].orEmpty()) {
                    if (kept != null && e.path !in kept) continue
                    val isOpen = e.kind == FileListing.Kind.FOLDER && (kept != null || e.path in open)
                    add(Row(e.path, depth, e.kind, isOpen, e.mark, e.path in nodes.marked, e.isIgnored))
                    if (isOpen) walk(e.path, depth + 1)
                }
            }
            walk(base, 0)
        }
    }

    val selectedRow get() = rows.firstOrNull { it.path == selected }
    fun entry(path: String) = nodes.entry(path)

    /** Файла больше нет; false и когда он в папке, которую не читали. */
    fun lacks(path: String) = entry(path) == null && (nodes.isGit || filter.isNotEmpty() || open.containsAll(parents(path)))

    private fun with(nodes: Nodes = this.nodes, open: Set<String> = this.open, filter: String = this.filter, base: String = this.base, selected: String? = this.selected) =
        FileTree(nodes, open, filter, base, selected)

    /** Новый список. Пропавшую выбранную строку сменяет та, что встала на её место. */
    fun take(nodes: Nodes): FileTree {
        val index = rows.indexOfFirst { it.path == selected }
        val next = with(nodes = nodes, base = if (base.isNotEmpty() && nodes.entry(base)?.kind != FileListing.Kind.FOLDER) "" else base)
        if (filter.isNotEmpty()) return next.onFile()
        if (next.selectedRow != null) return next
        return next.with(selected = next.rows.getOrNull(index.coerceIn(0, maxOf(0, next.rows.size - 1)))?.path)
    }

    /** При фильтре выбран файл, а не папка над ним. */
    private fun onFile() = if (selectedRow?.kind == FileListing.Kind.FILE) this
        else with(selected = rows.firstOrNull { it.kind == FileListing.Kind.FILE }?.path ?: selected)

    fun filtered(text: String): FileTree {
        if (text == filter) return this
        val next = with(filter = text)
        // найденная строка остаётся на виду, когда дерево снова целое
        return if (text.isEmpty()) selected?.let(next::reveal) ?: next else next.onFile()
    }

    fun select(path: String) = if (rows.any { it.path == path }) with(selected = path) else this

    fun openParents(path: String) = with(open = open + parents(path))

    /** Выбрать [path], открыв папки над ним. */
    fun reveal(path: String) = with(open = open + parents(path), base = if (base.isNotEmpty() && !path.startsWith("$base/")) "" else base, selected = path)

    /** Фильтр показывает папки найденного открытыми: тогда ничего не делает. */
    fun setOpen(folder: String, isOpen: Boolean) = if (filter.isNotEmpty()) this else with(open = if (isOpen) open + folder else open - folder)

    /** Показать содержимое одной [folder]; пустая — всю папку. */
    fun narrow(folder: String): FileTree {
        if (folder == base) return this
        if (folder.isEmpty()) return with(base = "").reveal(selected ?: base)
        // без git читают только открытую папку
        val next = with(base = folder, open = open + folder + parents(folder))
        return if (next.selectedRow != null) next else next.with(selected = next.rows.firstOrNull()?.path)
    }

    companion object {
        const val MAX_MATCHES = 500

        /** Место, с которого страница открывается, до первого списка; [folder] показана открытой, что бы ни помнилось. */
        fun at(open: Set<String>, selected: String?, folder: String? = null, narrowed: String? = null): FileTree {
            val all = HashSet(open)
            listOfNotNull(selected, folder, narrowed).forEach { all += parents(it) }
            folder?.let { all += it }; narrowed?.let { all += it }
            return FileTree(Nodes(FileListing()), all, "", narrowed.orEmpty(), selected ?: folder)
        }

        /** Символы управления и направления письма прятали бы или переставляли остаток имени: пишем их кодом. */
        fun shown(name: String): String {
            // 0x200D — соединитель внутри эмодзи
            fun hides(c: Int) = c != 0x200D && Character.getType(c).let { it == Character.CONTROL.toInt() || it == Character.FORMAT.toInt() }
            if (name.codePoints().noneMatch(::hides)) return name
            return buildString { name.codePoints().forEach { if (hides(it)) append("\\u{${it.toString(16)}}") else appendCodePoint(it) } }
        }

        /** Порядок путей, каким их показывает дерево: содержимое папки раньше файлов рядом с ней. */
        val order = Comparator<String> { a, b ->
            val left = a.split('/'); val right = b.split('/')
            val at = left.zip(right).indexOfFirst { (l, r) -> l != r }
            if (at < 0) left.size.compareTo(right.size)
            else compareValuesBy(left to at, right to at, { (path, i) -> i + 1 == path.size }, { (path, i) -> path[i].lowercase() }, { (path, i) -> path[i] })
        }

        fun parent(path: String) = path.substringBeforeLast('/', "")

        /** Папки над [path], ближайшая первой. */
        fun parents(path: String): List<String> = generateSequence(parent(path).ifEmpty { null }) { parent(it).ifEmpty { null } }.toList()
    }
}
