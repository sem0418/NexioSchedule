/** 全局文字变化动效：文字变更时旧字淡出、新字聚焦，状态只在协程里写。 */
package com.haooz.chedule.ui.components.text

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.haooz.chedule.ui.utils.isAndroidPlatform
import com.haooz.chedule.ui.utils.isAnimationBlurEnabled
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** 交叉淡入总时长（ms）。 */
private const val TEXT_MOTION_MILLIS = 320

/** 从 0 糊到满的时长（ms）。 */
private const val TEXT_MOTION_BLUR_ATTACK_MILLIS = 140

/** 从半路拉回满模糊的最短时长（ms），按剩余距离折算，别让它慢悠悠地爬。 */
private const val TEXT_MOTION_BLUR_REATTACK_MIN_MILLIS = 40

/**
 * 散焦时长（ms）。攻击一到位就立刻开始散，中间**不留保持段**。
 *
 * 单次换字总时长 = [TEXT_MOTION_BLUR_ATTACK_MILLIS] + 本值 = **450ms**，改一边记得补另一边。
 * 连续换字靠「散焦被新值 cancel → 重新攻击」维持模糊：在 8 和 6 之间来回，而不是停住。
 */
private const val TEXT_MOTION_BLUR_RELEASE_MILLIS = 180

/**
 * 模糊半径上限（dp）。
 *
 * 只糊到这个量级有原因：`renderEffect` 每处都要建一份离屏缓冲，半径越大离屏面积越大。
 */
private val TEXT_MOTION_BLUR = 8.dp

/**
 * 让范围内所有文字直接换、不走交叉模糊，同时**不建动效机器**（无状态 / 无 Animatable / 无循环）。
 * 借位页换数据、时间列这类静态标签都用它。
 */
val LocalTextMotionInstant = staticCompositionLocalOf { false }

/** 动画量惰性持有：不换字就永不实例化。 */
private class TextMotionAnims {
    val progress by lazy { Animatable(1f) }
    val blurLevel by lazy { Animatable(0f) }
}

/**
 * 文字变化时的交叉模糊过渡容器，[key] 判断文字是否变化。布局契约：调用方把自己的 modifier 交给 [modifier]（不直接贴 Text）。
 * @param key 用于比较的文字内容，相等即视为未变。
 * @param textAlign 传给 Text 的对齐方式，只影响过渡态两条文字的落点；稳态容器不挂载，对齐由 Text 自己处理。
 * @param content 绘制文字：参数是文字与应施加的修饰。
 * 过渡态：旧/新字各画一份（透明度挂在文字自身），容器宽取较大者；父级固定宽度时两条同宽、落点为 0（与稳态一致），
 * 松约束时各为固有宽度，短的一条按 [textAlign] 靠边；靠父级居中的文字须自己传 `textAlign = TextAlign.Center`。
 */
@Composable
internal fun <T : Any> TextMotionBox(
    key: T,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
    content: @Composable (text: T, modifier: Modifier) -> Unit,
) {
    // 组合期读静态 local：值翻转时本子树整体重组，正好在此收摊/重开
    if (LocalTextMotionInstant.current) {
        content(key, modifier)
        return
    }

    // 当前该画的新文字。
    var displayed by remember { mutableStateOf(key) }
    // 正在淡出的旧文字；非 null 即处于交叉淡入态。
    var outgoing by remember { mutableStateOf<T?>(null) }
    // 模糊包络是否还在（含保持 / 散焦阶段）。只在「起 / 收」两处翻转，不逐帧重组。
    var blurActive by remember { mutableStateOf(false) }
    val anims = remember { TextMotionAnims() }
    val useBlur = remember { isAnimationBlurEnabled }
    val canAnimate = remember { isAndroidPlatform || useBlur }
    // 用 State 承接最新的 key，动画循环只起一次，新值由 snapshotFlow 送进来。
    val latestKey by rememberUpdatedState(key)

    // 动画循环只起一次（单位是 Unit）
    // 单循环 + collectLatest：新值到达时掐掉上一段，模糊停在当前值，再由下一段接住。
    LaunchedEffect(Unit) {
        var isFirstEmission = true
        snapshotFlow { latestKey }.collectLatest { newKey ->
            if (isFirstEmission) {
                // 首帧只是「出现」，不是「变化」，不播动画
                isFirstEmission = false
                displayed = newKey
                outgoing = null
                return@collectLatest
            }
            if (newKey == displayed) return@collectLatest
            // 并发配额已满时直接换字，避免同时创建大量文字图层。
            if (!canAnimate || !TextMotionBudget.tryAcquire()) {
                displayed = newKey
                outgoing = null
                blurActive = false
                anims.progress.snapTo(1f)
                if (useBlur) anims.blurLevel.snapTo(0f)
                return@collectLatest
            }
            try {
                val progress = anims.progress
                // 交叉淡入：上一段已经播完（稳态）才从 0 起；半途换字接着当前进度走
                if (progress.value >= 1f) progress.snapTo(0f)
                outgoing = displayed
                displayed = newKey
                suspend fun fadeText() {
                    val remaining =
                        ((1f - progress.value) * TEXT_MOTION_MILLIS).roundToInt().coerceAtLeast(1)
                    progress.animateTo(1f, tween(remaining, easing = FastOutSlowInEasing))
                    outgoing = null
                }

                if (useBlur) {
                    val blurLevel = anims.blurLevel
                    blurActive = true
                    coroutineScope {
                        launch { fadeText() }
                        val from = blurLevel.value
                        if (from < 1f) {
                            val attack = ((1f - from) * TEXT_MOTION_BLUR_ATTACK_MILLIS)
                                .roundToInt()
                                .coerceIn(TEXT_MOTION_BLUR_REATTACK_MIN_MILLIS, TEXT_MOTION_BLUR_ATTACK_MILLIS)
                            blurLevel.animateTo(
                                1f,
                                tween(attack, easing = if (from > 0f) LinearOutSlowInEasing else FastOutSlowInEasing),
                            )
                        }
                        blurLevel.animateTo(
                            0f,
                            tween(TEXT_MOTION_BLUR_RELEASE_MILLIS, easing = FastOutSlowInEasing),
                        )
                    }
                    blurActive = false
                } else {
                    fadeText()
                }
            } finally {
                TextMotionBudget.release()
            }
        }
    }

    if (outgoing == null && !blurActive) {
        // 稳态：不套额外节点，调用方的 modifier 原样落到唯一的 Text 上。
        content(displayed, modifier)
        return
    }

    // 过渡态：旧字与新字各画一份，叠在同一原点；模糊只在**最外层**套一次。
    // outgoing 可能已经清掉（淡入走完）而模糊还在散 —— 这时只画一条，但模糊层不能撤。
    val out = outgoing
    val progress = anims.progress
    Layout(
        modifier = if (useBlur) {
            modifier.graphicsLayer {
                val blurPx = TEXT_MOTION_BLUR.toPx() * anims.blurLevel.value
                renderEffect = if (blurPx > 0.01f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
            }
        } else modifier,
        content = {
            if (out != null) {
                content(
                    out,
                    Modifier.graphicsLayer { alpha = 1f - progress.value },
                )
                content(
                    displayed,
                    Modifier.graphicsLayer { alpha = progress.value },
                )
            } else {
                // 淡入已走完、模糊还在散：只画最终字，alpha 恒为 1
                content(displayed, Modifier)
            }
        },
    ) { measurables, constraints ->
        val outPlaceable = if (out != null) measurables[0].measure(constraints) else null
        val inPlaceable = measurables[measurables.size - 1].measure(constraints)

        val width = maxOf(outPlaceable?.width ?: 0, inPlaceable.width)
        val height = maxOf(outPlaceable?.height ?: 0, inPlaceable.height)

        layout(width, height) {
            // 竖直方向一律贴顶：折行数变化时首行不动，比居中（整块下沉半行）稳。
            outPlaceable?.place(alignX(outPlaceable.width, width, textAlign, layoutDirection), 0)
            inPlaceable.place(alignX(inPlaceable.width, width, textAlign, layoutDirection), 0)
        }
    }
}

/**
 * 过渡态里一条文字的横向落点。
 *
 * 只在盒子比文字宽时才有偏移 —— 盒子宽 = 两条的较大值，所以宽的那条恒为 0（边界都不动），
 * 短的这条按对齐方式靠边：右对齐就贴右，居中就居中。
 *
 * 父级给固定宽度时两条同宽，[textWidth] == [boxWidth]，恒返回 0，对既有布局零影响。
 */
private fun alignX(
    textWidth: Int,
    boxWidth: Int,
    textAlign: TextAlign?,
    layoutDirection: LayoutDirection,
): Int {
    val slack = boxWidth - textWidth
    if (slack <= 0) return 0
    val ltr = layoutDirection == LayoutDirection.Ltr
    return when (textAlign) {
        TextAlign.Center -> slack / 2
        TextAlign.End -> if (ltr) slack else 0
        TextAlign.Start -> if (ltr) 0 else slack
        TextAlign.Right -> slack
        // Left / Justify / Unspecified / null 都按起点处理：左对齐是默认观感
        else -> 0
    }
}

/**
 * 同时进行中的文字动效配额。整屏文字同帧全变（切周/换课表/切主题或语言）时每处都要建离屏模糊层，数百层叠一帧必掉帧；
 * 故设硬上限，超出配额直接换字不播动效。计数器只在主线程读写，不做并发保护。
 */
internal object TextMotionBudget {

    /** 同一时刻最多允许多少处文字做动效。 */
    private const val MAX_CONCURRENT = 48

    private var active = 0

    fun tryAcquire(): Boolean {
        if (active >= MAX_CONCURRENT) return false
        active += 1
        return true
    }

    fun release() {
        if (active > 0) active -= 1
    }
}
