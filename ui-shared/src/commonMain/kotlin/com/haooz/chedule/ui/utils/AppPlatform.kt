package com.haooz.chedule.ui.utils

import com.haooz.softglass.platform.isRenderEffectSupported

/**
 * 当前运行平台。
 *
 * 平台分支用 [appPlatform] / [isIosPlatform]；判断原生宿主是否接管 chrome 用 `hostNavigation`，两者语义不同不可混用。
 */
enum class AppPlatform { Android, Ios, Desktop }

expect fun currentAppPlatform(): AppPlatform

val isIosPlatform: Boolean get() = currentAppPlatform() == AppPlatform.Ios

val isAndroidPlatform: Boolean get() = currentAppPlatform() == AppPlatform.Android

val isDesktopPlatform: Boolean get() = currentAppPlatform() == AppPlatform.Desktop

/** Android 校版的页面和文字过渡采用轻量动画，减少逐帧离屏渲染。 */
internal val isAnimationBlurEnabled: Boolean
    get() = !isAndroidPlatform && isRenderEffectSupported()
