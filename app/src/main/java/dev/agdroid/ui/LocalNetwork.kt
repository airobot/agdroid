package dev.agdroid.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.VisibleForTesting

/** Доступ к устройствам своей сети: с Android 17 его даёт пользователь, раньше хватало INTERNET. */
object LocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /** В тестах — версия Android, которой у Robolectric ещё нет. */
    @VisibleForTesting
    internal var sdk = Build.VERSION.SDK_INT

    fun missing(c: Context) = sdk >= 37 && c.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED
}
