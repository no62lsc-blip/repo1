package kr.opsalert.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object Permissions {
    val required: Array<String> = buildList {
        add(Manifest.permission.RECEIVE_SMS)
        add(Manifest.permission.READ_SMS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    fun missing(context: Context): List<String> =
        required.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }

    fun label(permission: String): String = when (permission) {
        Manifest.permission.RECEIVE_SMS -> "문자 수신"
        Manifest.permission.READ_SMS -> "문자 읽기 (장문·기존 문자)"
        "android.permission.POST_NOTIFICATIONS" -> "알림"
        else -> permission.substringAfterLast('.')
    }
}
