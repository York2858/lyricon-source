/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.app.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.URI

/**
 * Android 17 (API 37) 起，访问 192.168/10/172.16 等局域网地址需要运行时权限
 * `ACCESS_LOCAL_NETWORK`。低版本系统没有该权限，一律视为已授权。
 *
 * 平台常量只在 API 37 提供，这里使用字符串，避免低版本运行时的类校验问题。
 */
object LocalNetworkAccess {

    const val PERMISSION: String = "android.permission.ACCESS_LOCAL_NETWORK"

    private const val MIN_SDK = 37

    fun isRequired(): Boolean = Build.VERSION.SDK_INT >= MIN_SDK

    fun isGranted(context: Context): Boolean =
        !isRequired() ||
            ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun needsRequest(context: Context): Boolean = !isGranted(context)

    /**
     * 仅当目标地址看起来属于局域网时才需要申请权限。
     * 公网域名/公网 IP 走普通网络，不应弹出「本地网络」授权框。
     */
    fun needsRequestFor(context: Context, baseUrl: String?): Boolean =
        needsRequest(context) && isLocalAddress(baseUrl)

    private fun isLocalAddress(baseUrl: String?): Boolean {
        val host = runCatching { URI(baseUrl.orEmpty()).host }
            .getOrNull()?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]")
            ?.substringBefore('%')
            ?: return false
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".local")) return true

        val octets = host.split('.')
        if (octets.size == 4) {
            val values = octets.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
            val a = values[0]
            val b = values[1]
            return a == 10 || a == 127 ||
                (a == 192 && b == 168) ||
                (a == 172 && b in 16..31) ||
                (a == 169 && b == 254)
        }
        if (host.contains(':')) {
            return host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80")
        }
        // 单标签主机名（如 nas、router）通常由路由器/局域网 DNS 解析。
        return !host.contains('.')
    }
}
