package dev.agdroid.ui

import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Хранилища страниц (iOS Pages/PhoneWeb.swift `PhoneBrowserStore`): все `--persistent` делят одно сохраняемое,
 * у каждой обычной своё, которое удаляется вместе со страницей. Без профилей в WebView (старый WebView) все
 * страницы остаются в общем хранилище по умолчанию, как раньше.
 */
object PageProfiles {
    private const val SAVED = "agdroid-persistent"
    private const val PAGE = "agdroid-page-"
    private var swept = false

    private val supported by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }

    /** Вызывать сразу после создания [view], до любой загрузки. */
    fun attach(view: WebView, page: String, persistent: Boolean) {
        if (!supported) return
        val store = ProfileStore.getInstance()
        // хранилища страниц, закрытых прошлым процессом: ни одна их страница уже не открыта
        if (!swept) { swept = true; store.allProfileNames.filter { it.startsWith(PAGE) }.forEach { runCatching { store.deleteProfile(it) } } }
        val name = if (persistent) SAVED else PAGE + page
        store.getOrCreateProfile(name)
        WebViewCompat.setProfile(view, name)
    }

    /**
     * Страница закрыта: её куки и хранилище уходят с ней. Загруженный профиль WebView не удаляет до конца процесса
     * («in-use» и после destroy), поэтому чистим его, а сам профиль удаляет следующий запуск.
     */
    fun drop(page: String) {
        if (!supported) return
        val profile = ProfileStore.getInstance().getProfile(PAGE + page) ?: return
        profile.cookieManager.removeAllCookies(null)
        profile.webStorage.deleteAllData()
    }
}
