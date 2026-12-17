package dev.agdroid.ssh

import dev.agdroid.core.AnswerOutcome
import dev.agdroid.core.Remote
import dev.agdroid.core.presenceAccepted
import kotlinx.serialization.json.JsonObject

/** Ответ на удержанный вопрос Claude (docs/protocol/02 §3.3): JSON ответа на stdin, 15 с. */
fun HostConnection.answerQuestion(paneId: String, answer: JsonObject): AnswerOutcome = try {
    val r = run(Remote.agtermctl("question answer --pane-id ${Remote.shQuote(paneId)} --json"), stdin = answer.toString() + "\n", timeoutMs = 15_000)
    AnswerOutcome.parse(r.status, r.stdout)
} catch (e: Exception) {
    AnswerOutcome.Unknown(dev.agdroid.core.UiText.from(e))
}

/** Аренда «панель открыта на телефоне» (§3.4); true — мак принял. */
fun HostConnection.questionPresence(paneId: String, viewer: String, close: Boolean = false): Boolean = runCatching {
    val cmd = "question presence --pane-id ${Remote.shQuote(paneId)} --viewer ${Remote.shQuote(viewer)}" + (if (close) " --close" else "") + " --json"
    presenceAccepted(run(Remote.agtermctl(cmd), timeoutMs = 5000).stdout)
}.getOrDefault(false)
