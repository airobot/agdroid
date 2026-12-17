package dev.agdroid.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Возвращает слежение после перезагрузки телефона и после обновления приложения: иначе уведомления
 * молчат, пока приложение не откроют. BOOT_COMPLETED приходит после первой разблокировки — ключ
 * телефона в Keystore к этому времени доступен. Служба specialUse запускаться с загрузки может (Android 15+
 * запрещает это только dataSync, camera, mediaPlayback и подобным типам). Оболочки производителей
 * (Honor, Huawei, Xiaomi) без разрешения «Автозапуск» эти события приложению не доставляют вовсе.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        if (!WatchService.enabled(context)) return
        // система может запретить фоновый запуск (оболочка производителя, режим экономии): не падаем,
        // слежение поднимется при следующем открытии приложения
        runCatching { WatchService.start(context) }
    }

    companion object {
        val ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
