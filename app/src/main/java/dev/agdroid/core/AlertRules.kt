package dev.agdroid.core

/**
 * Когда показать уведомление «сессия ждёт вас» — правила agterm `PhonePush` (docs/protocol/03 §4.2), повторённые на телефоне:
 * - эпизод: от первого вопроса/blocked до момента, когда нет ни того, ни другого; в эпизоде одно уведомление;
 * - вопрос в каталоге значит, что agterm уже счёл мак свободным; просто blocked — ждём, пока мак освободится ([away]);
 * - 10 минут тишины по сессии после уведомления: новый эпизод молчит, если в нём нет нового вопроса;
 * - сессию, открытую на телефоне, не уведомляем.
 */
class AlertRules(private val quietMs: Long = 600_000) {

    data class Alert(val sessionId: String, val sessionName: String, val window: String, val questionId: String?, val questionTitle: String?)

    private class Episode { var done = false }

    private val episodes = mutableMapOf<String, Episode>()
    private val lastAlertAt = mutableMapOf<String, Long>()
    private val lastQuestion = mutableMapOf<String, String>()

    /** Есть эпизод, который ждёт только того, что мак освободится: надо проверять [away]. */
    var needsAwayCheck = false
        private set

    fun update(items: List<SessionRow.Item>, away: Boolean, nowMs: Long, watching: String? = null): List<Alert> {
        // усыплённую мак держит: ни уведомления, ни «ждёт вас», пока её эпизод не показан
        val waiting = items.distinctBy { it.session.id }.filter { it.session.needsYou && it.snooze?.held != true }
        episodes.keys.retainAll(waiting.map { it.session.id }.toSet())
        val out = mutableListOf<Alert>()
        var pending = false
        for (row in waiting) {
            val s = row.session
            val ep = episodes.getOrPut(s.id) { Episode() }
            if (ep.done) continue
            if (s.id == watching) continue
            val ask = s.question?.let { PresentationAsk.of(it.ask) }
            val qid = ask?.id ?: s.question?.let { "held" }
            if (qid == null && !away) { pending = true; continue }
            val last = lastAlertAt[s.id]
            val freshQuestion = qid != null && qid != lastQuestion[s.id]
            ep.done = true
            if (last != null && nowMs - last < quietMs && !freshQuestion) continue // тишина: эпизод молчит
            lastAlertAt[s.id] = nowMs
            if (qid != null) lastQuestion[s.id] = qid
            out += Alert(s.id, s.name.ifBlank { "agterm" }.take(64), row.window, qid, ask?.title)
        }
        needsAwayCheck = pending
        return out
    }
}

/**
 * Свободен ли мак — правило agterm `macInUse` (docs/protocol/03 §4.2): экран заблокирован (у автора блокировка
 * сразу при сне экрана), либо включён таймер неактивности и ввода не было дольше него.
 */
object MacAway {
    private const val SETTINGS = "\$HOME/Library/Application Support/agterm/settings.json"

    /** Печатает `<заблокирован 0|1> <простой, с> <таймер, мин|none>`. */
    val probe = "locked=\$(/usr/sbin/ioreg -n Root -d1 | grep -c '\"CGSSessionScreenIsLocked\"=Yes'); " +
        "idle=\$(/usr/sbin/ioreg -c IOHIDSystem | awk '/HIDIdleTime/ {print int(\$NF/1000000000); exit}'); " +
        "timer=\$(/usr/bin/plutil -extract macIdleMinutes raw -o - \"$SETTINGS\" 2>/dev/null || echo none); " +
        "echo \"agdroid-away \$locked \$idle \$timer\""

    private val timers = setOf(2, 5, 10, 30)

    /** null — не разобрали ответ (считаем, что мак занят). */
    fun parse(out: String): Boolean? {
        val line = out.lines().firstOrNull { it.startsWith("agdroid-away ") } ?: return null
        val p = line.split(' ')
        if (p.size < 4) return null
        val locked = p[1].toIntOrNull() ?: return null
        if (locked > 0) return true
        val idle = p[2].toLongOrNull() ?: return false
        val timer = p[3].toIntOrNull()?.takeIf { it in timers } ?: return false
        return idle >= timer * 60L
    }
}
