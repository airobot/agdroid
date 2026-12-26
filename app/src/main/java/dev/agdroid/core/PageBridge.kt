package dev.agdroid.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Мост HTML-страницы к маку (04 §4.2, iOS `HtmlOverlayBridge` и `HtmlPageWebView.handleBridgeRequest`): кнопки и формы
 * `data-agterm` и `window.agterm.request` уходят кадром `bridge` как есть, умолчания подставляет мак. Только у
 * `file`-страниц: их HTML написал автор, а markdown, текст и ссылка приходят из чужого вывода.
 */
object PageBridge {
    /** Имя объекта, который WebView вставляет в кадры своего origin (`WebViewCompat.addWebMessageListener`). */
    const val LISTENER = "agtermBridge"

    fun bridged(source: PageSource) = source is PageSource.File

    /** Свою перезагрузку и навигацию без адреса page-строка выполняет на телефоне (iOS `addressesOwnPage`). */
    fun addressesOwnPage(body: JsonObject): Boolean {
        val cmd = (body["cmd"] as? JsonPrimitive)?.contentOrNull
        if (cmd != "session.overlay.reload" && cmd != "session.overlay.navigate") return false
        val args = body["args"] as? JsonObject
        return listOf(body["target"], args?.get("targets"), args?.get("window")).all { it == null || it is JsonNull }
    }

    sealed interface Own {
        /**
         * [current] — текущий адрес страницы, по умолчанию true (как у `HtmlBridge.withDefaults` перед
         * `PanePages.ownCommand` на iPhone); только явное `current: false` перезагружает исходный адрес.
         */
        data class Reload(val current: Boolean) : Own
        data class Navigate(val to: String?) : Own
        data class Invalid(val error: String) : Own
    }

    fun own(body: JsonObject): Own {
        val rawArgs = body["args"]
        if (rawArgs != null && rawArgs !is JsonNull && rawArgs !is JsonObject) {
            return Own.Invalid("invalid request: args must be an object")
        }
        val args = rawArgs as? JsonObject
        return if ((body["cmd"] as? JsonPrimitive)?.content == "session.overlay.reload") {
            val rawCurrent = args?.get("current")
            if (rawCurrent == null || rawCurrent is JsonNull) {
                Own.Reload(current = true)
            } else {
                val current = (rawCurrent as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                    ?: return Own.Invalid("invalid request: current must be a boolean")
                Own.Reload(current)
            }
        } else {
            val rawTo = args?.get("to")
            if (rawTo == null || rawTo is JsonNull) Own.Navigate(null)
            else if (rawTo is JsonPrimitive && rawTo.isString) Own.Navigate(rawTo.content)
            else Own.Invalid("invalid request: to must be a string")
        }
    }

    /** Тексты отказов мака (`OverlayHtmlError`), чтобы страница видела то же, что видит на маке и на iPhone. */
    const val NAVIGATION = "session.overlay.navigate requires back, forward, browser or finder"
    const val REMOTE_FILE = "the page's file is on another Mac"
    fun noHistory(to: String) = "no page to go $to to"

    /** Ответ мака на `bridge`: `result` (или пустой объект) либо ошибка; поля, которых телефон не знает, доходят до страницы. */
    fun reply(raw: String): Pair<JsonElement?, String?> {
        val o = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null to "invalid reply"
        if ((o["ok"] as? JsonPrimitive)?.booleanOrNull != true)
            return null to ((o["error"] as? JsonPrimitive)?.contentOrNull ?: "request failed")
        return (o["result"]?.takeIf { it !is JsonNull } ?: JsonObject(emptyMap())) to null
    }

    /** Сообщение странице: ответ на её запрос [id]. */
    fun answer(id: Int, result: JsonElement?, error: String?): String = buildJsonObject {
        put("id", id)
        if (error != null) put("error", error) else put("result", result ?: JsonObject(emptyMap()))
    }.toString()

    /**
     * Страница без `--js`: WebView не умеет пускать скрипт отдельно от страницы, как мир WebKit на iPhone, поэтому
     * JavaScript включён, а политика пускает только наши скрипты с [nonce]. `frame-src 'self'`: чужой фрейм политику не
     * наследует и запустил бы свои скрипты; фреймы своего origin получают ту же политику.
     */
    fun noScriptPolicy(nonce: String) = "script-src 'nonce-$nonce'; object-src 'none'; frame-src 'self'"

    /**
     * Скрипт моста: адаптер `data-agterm` (iOS `adapterScript`, дословно по поведению) и с [javascript] —
     * `window.agterm.request`. Запросы и ответы — строки JSON через [LISTENER], ответ находит свой запрос по id.
     */
    fun script(javascript: Boolean): String = PRELUDE + ADAPTER + (if (javascript) HELPER else "") + "})();"

    private const val PRELUDE = """(() => {
  const port = window.$LISTENER;
  if (!port) return;
  delete window.$LISTENER;
  let next = 1;
  const waiting = new Map();
  port.addEventListener('message', (event) => {
    let reply;
    try { reply = JSON.parse(event.data); } catch (_) { return; }
    const done = waiting.get(reply.id);
    if (!done) return;
    waiting.delete(reply.id);
    if (typeof reply.error === 'string') done.reject(new Error(reply.error)); else done.resolve(reply.result);
  });
  const post = (body) => new Promise((resolve, reject) => {
    const id = next++;
    waiting.set(id, {resolve, reject});
    port.postMessage(JSON.stringify({id, body}));
  });
"""

    private const val ADAPTER = """
  const show = (el, text) => {
    const selector = el.getAttribute('data-agterm-into');
    const into = selector ? document.querySelector(selector) : null;
    if (into) into.textContent = text;
  };
  const shown = (result) => {
    if (result && typeof result.text === 'string') return result.text;
    return JSON.stringify(result ?? {});
  };
  const formArgs = (form, args, submitter) => {
    const seen = new Set();
    for (const control of form.elements) {
      const name = control.name;
      if (!name || control.matches(':disabled')) continue;
      const type = (control.type || '').toLowerCase();
      if (['submit', 'button', 'reset', 'image'].includes(type) && control !== submitter) continue;
      if (type === 'file') throw new Error(`file inputs are not supported: ${'$'}{name}`);
      if (type === 'radio' && !control.checked) continue;
      let value;
      if (type === 'checkbox') {
        value = control.checked;
      } else if (type === 'number') {
        if (control.value === '') continue;
        value = control.valueAsNumber;
        if (!Number.isFinite(value)) throw new Error(`not a number: ${'$'}{name}`);
      } else if (control instanceof HTMLSelectElement && control.multiple) {
        const picked = Array.from(control.selectedOptions);
        if (picked.length > 1) throw new Error(`more than one value for ${'$'}{name}`);
        if (picked.length === 0) continue;
        value = picked[0].value;
      } else {
        value = control.value;
      }
      if (seen.has(name)) throw new Error(`more than one value for ${'$'}{name}`);
      seen.add(name);
      args[name] = value;
    }
    return args;
  };
  const send = (el, form, submitter) => {
    const body = {cmd: el.getAttribute('data-agterm')};
    const target = el.getAttribute('data-agterm-target');
    if (target !== null) body.target = target;
    try {
      const base = el.getAttribute('data-agterm-args');
      let args = base === null ? undefined : JSON.parse(base);
      if (form) args = formArgs(form, args ?? {}, submitter);
      if (args !== undefined) body.args = args;
    } catch (error) {
      show(el, error.message);
      return;
    }
    post(body).then((result) => show(el, shown(result)), (error) => show(el, error.message));
  };
  document.addEventListener('submit', (event) => {
    const form = event.target;
    if (!(form instanceof HTMLFormElement) || !form.hasAttribute('data-agterm')) return;
    event.preventDefault();
    send(form, form, event.submitter);
  }, true);
  document.addEventListener('click', (event) => {
    const el = event.target instanceof Element ? event.target.closest('[data-agterm]') : null;
    if (!el || el instanceof HTMLFormElement || el.closest('form[data-agterm]')) return;
    if (el instanceof HTMLButtonElement && el.type !== 'button') return;
    event.preventDefault();
    send(el, null, null);
  }, true);
"""

    // второй аргумент — конверт запроса, а не сами аргументы, как на маке
    private const val HELPER = """
  const request = (cmd, {target, args} = {}) => {
    const body = {cmd};
    if (target !== undefined) body.target = target;
    if (args !== undefined) body.args = args;
    return post(body);
  };
  Object.defineProperty(window, 'agterm', {value: Object.freeze({request}), enumerable: false});
"""
}
