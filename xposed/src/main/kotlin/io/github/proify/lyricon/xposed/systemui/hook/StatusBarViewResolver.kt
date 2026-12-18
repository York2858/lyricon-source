/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("unused")

package io.github.proify.lyricon.xposed.systemui.hook

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.proify.lyricon.xposed.logger.YLog
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 状态栏视图解析工具类 (StatusBarViewResolver)
 * 职责：通过 Hook 拦截系统资源加载过程，捕获状态栏根视图 (Root View) 并分发给订阅者。
 */
object StatusBarViewResolver {

    /**
     * 状态栏视图获取成功的回调定义
     */
    typealias OnViewResolvedListener = (statusBarRoot: ViewGroup) -> Unit

    private val registry = CopyOnWriteArrayList<OnViewResolvedListener>()
    @Volatile
    private var isInitialized = false

    /**
     * 订阅状态栏视图。
     * 如果 Hook 触发时视图加载完成，将通知所有订阅者。
     * @param listener 接收 ViewGroup 的回调函数
     */
    fun subscribe(listener: OnViewResolvedListener) {
        registry.addIfAbsent(listener)
    }

    /**
     * 取消订阅
     */
    fun unsubscribe(listener: OnViewResolvedListener) {
        registry.remove(listener)
    }

    /**
     * 启动拦截任务
     * @param module XposedModule 实例
     * @param context 系统上下文（建议使用 SystemUI 的 Context）
     * @param classLoader 对应的 ClassLoader
     */
    @SuppressLint("DiscouragedApi")
    fun init(
        module: XposedModule,
        context: Context,
        classLoader: ClassLoader = context.classLoader
    ) {
        if (isInitialized) return

        val targetId = context.resources.getIdentifier(
            "status_bar",
            "layout",
            context.packageName
        )

        if (targetId == 0) return

        try {
            val inflaterClass = classLoader.loadClass("android.view.LayoutInflater")
            val inflateMethod = inflaterClass.getDeclaredMethod(
                "inflate",
                Int::class.javaPrimitiveType,
                ViewGroup::class.java,
                Boolean::class.javaPrimitiveType
            )

            @Suppress("ObjectLiteralToLambda")
            module.hook(inflateMethod).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    val currentLayoutId = chain.args[0] as Int

                    if (currentLayoutId == targetId) {
                        val viewGroup = result as? ViewGroup
                        viewGroup?.let { root ->
                            notifyAll(root)
                        }
                    }
                    return result
                }

            })
            isInitialized = true
        } catch (t: Throwable) {
            YLog.error("StatusBarViewResolver", "Error during LayoutInflater inflation hook", t)
        }
    }

    /**
     * 兜底扫描已附着到 WindowManagerGlobal 的状态栏根视图。
     *
     * 重启或冷启动阶段，如果 SystemUI 在 LayoutInflater Hook 安装前已完成 status_bar 布局加载，
     * 通过 WindowManagerGlobal 找回 TYPE_STATUS_BAR 窗口根视图并补发给订阅者。
     */
    @SuppressLint("PrivateApi", "DiscouragedApi")
    fun discoverExisting(context: Context): Boolean {
        return runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wmg = wmgClass.getMethod("getInstance").invoke(null) ?: return false
            val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            val paramsField = wmgClass.getDeclaredField("mParams").apply { isAccessible = true }
            val views = (viewsField.get(wmg) as? List<*>)?.toList().orEmpty()
            val params = (paramsField.get(wmg) as? List<*>)?.toList().orEmpty()

            val statusBarId = context.resources.getIdentifier("status_bar", "id", context.packageName)
            var found = false
            for (i in views.indices) {
                val root = views[i] as? ViewGroup ?: continue
                if (!root.isAttachedToWindow) continue
                val lp = params.getOrNull(i) as? WindowManager.LayoutParams
                val isStatusBarWindow = lp?.type == WindowManager.LayoutParams.TYPE_STATUS_BAR
                val statusBarChild = if (statusBarId != 0) root.findViewById<View>(statusBarId) else null
                if (isStatusBarWindow || statusBarChild is ViewGroup) {
                    val resolved = (statusBarChild as? ViewGroup) ?: root
                    YLog.info("StatusBarViewResolver", "Discovered existing status bar window: $resolved")
                    notifyAll(resolved)
                    found = true
                }
            }
            found
        }.onFailure {
            YLog.warning("StatusBarViewResolver", "discoverExisting failed: ${it.message}")
        }.getOrDefault(false)
    }

    private fun notifyAll(view: ViewGroup) {
        registry.forEach { it.invoke(view) }
    }
}
