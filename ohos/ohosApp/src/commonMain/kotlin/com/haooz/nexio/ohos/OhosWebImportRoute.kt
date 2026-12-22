package com.haooz.nexio.ohos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.haooz.chedule.data.model.Course
import com.haooz.chedule.data.platform.showToast
import com.haooz.chedule.i18n.ChromeStr
import com.haooz.chedule.i18n.ImportStr
import com.haooz.chedule.ui.navigation.AppRouter
import com.haooz.chedule.ui.web.CampusEduImport
import com.haooz.chedule.ui.web.WebHostConfig
import com.haooz.chedule.ui.web.WebHostEvents
import com.haooz.chedule.viewmodel.courseViewModel
import com.haooz.chedule.viewmodel.scheduleViewModel
import com.haooz.nexioui.window.isTabletWidth
import com.haooz.nexioui.navigationback.NavigationBackHandlerFor

/**
 * 鸿蒙的网页导入页（纯 ArkUI 界面）。
 *
 * 网页、顶栏、底部条、弹窗全由 ArkTS 绘制；本层只做路由生命周期、导入结果落库与收尾、系统返回键转发。
 * 不发布 Compose 的 doc chrome：那套「一层一个 Navigation 壳」会在转场时与新页顶栏同时出现两套按钮，退出时还比网页先走。
 */
@Composable
fun OhosWebImportRoute(router: AppRouter) {
    val courseViewModel = courseViewModel()
    val scheduleViewModel = scheduleViewModel()
    val scheduleNames by scheduleViewModel.scheduleNames.collectAsState()
    val currentScheduleName by scheduleViewModel.currentScheduleName.collectAsState()

    val currentCoursesImported by rememberUpdatedState<(List<Course>) -> Unit> { courses ->
        // 桥接层已为导入课程设置 scheduleId（目标课表，空为当前课表）
        val targetScheduleId = courses.firstOrNull()?.scheduleId?.takeIf { it.isNotEmpty() }
        if (targetScheduleId != null && targetScheduleId != currentScheduleName) {
            scheduleViewModel.saveCoursesToSchedule(targetScheduleId, courses)
        } else {
            courseViewModel.replaceCourses(courses)
        }
        scheduleViewModel.refreshScheduleList()
        showToast(ImportStr.coursesSavedN(courses.size))
    }
    val currentTaskCompleted by rememberUpdatedState {
        ohosWebPrepareExit()
        router.popBack()
    }

    val events = remember {
        WebHostEvents(
            onCoursesImported = { courses -> currentCoursesImported(courses) },
            onTaskCompleted = { currentTaskCompleted() },
        )
    }

    val host = rememberOhosWebHost(
        WebHostConfig(
            importUrl = CampusEduImport.scheduleUrl,
            campusImport = true,
            isDesktopMode = isTabletWidth(),
            // 网页顶部让位由 ArkUI 按自绘顶栏高度算
            contentTopPadding = 0.dp,
            schoolName = ChromeStr.educationalImport(),
            scheduleNames = scheduleNames,
            currentScheduleName = currentScheduleName,
        ),
        events,
    )

    NavigationBackHandlerFor(
        enabled = true,
        onBackCompleted = {
            if (host.canGoBack()) {
                host.goBack()
            } else {
                ohosWebPrepareExit()
                router.popBack()
            }
        },
        onBackCancelled = {},
    )

    // 空占位：内容全在 ArkUI 的 Web 层（画在覆盖层 Compose 之上）
    Box(modifier = Modifier.fillMaxSize())

    DisposableEffect(Unit) {
        // ArkTS 顶栏的「返回」在网页没有历史时转回来
        ohosWebRequestClose = {
            ohosWebPrepareExit()
            router.popBack()
        }
        onDispose {
            ohosWebRequestClose = null
        }
    }
}
