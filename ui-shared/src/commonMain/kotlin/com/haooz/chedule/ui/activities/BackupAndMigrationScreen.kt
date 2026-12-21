/** 课表导入 / 导出页面；平台专有能力由宿主注入，见各参数注释。 */
package com.haooz.chedule.ui.activities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.haooz.chedule.data.backup.NoopScheduleFileController
import com.haooz.chedule.data.backup.ScheduleFileController
import com.haooz.chedule.data.backup.encodeBackupJson
import com.haooz.chedule.data.holiday.HolidayBeforeCourseExclusion
import com.haooz.chedule.data.holiday.HolidayCourseExclusion
import com.haooz.chedule.data.holiday.HolidayEndCourseExclusion
import com.haooz.chedule.data.holiday.HolidayEntry
import com.haooz.chedule.data.holiday.HolidayManager
import com.haooz.chedule.data.holiday.TeachingWeekReorganizationRule
import com.haooz.chedule.data.model.Course
import com.haooz.chedule.data.model.TeachingWeekReorganization
import com.haooz.chedule.data.platform.showToast
import com.haooz.chedule.data.repo.CourseRepository
import com.haooz.chedule.data.repo.DayScheduleResolver
import com.haooz.chedule.data.util.formatIcsTimestamp
import com.haooz.chedule.data.util.plusDays
import com.haooz.chedule.i18n.BackupStr
import com.haooz.chedule.i18n.CommonStr
import com.haooz.nexioui.dropdown.OptionDropdownMenu
import com.haooz.nexioui.cardexpand.CardExpand
import com.haooz.chedule.ui.components.NoopWatchSyncController
import com.haooz.chedule.ui.components.WatchSyncController
import com.haooz.chedule.ui.components.WatchSyncSheet
import com.haooz.chedule.ui.components.pageTopExtra
import com.haooz.chedule.ui.components.text.miuix.Text as Text
import com.haooz.chedule.ui.utils.buildShareScheduleMap
import com.haooz.chedule.viewmodel.ScheduleViewModel
import com.haooz.chedule.viewmodel.scheduleViewModel
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.isoDayNumber
import com.haooz.nexioui.button.ButtonDefaults
import com.haooz.nexioui.card.Card
import com.haooz.nexioui.dropdown.DropdownEntry
import com.haooz.nexioui.dropdown.DropdownItem
import com.haooz.nexioui.scaffold.Scaffold
import com.haooz.nexioui.smalltitle.SmallTitle
import com.haooz.nexioui.button.FlatTextButton
import com.haooz.nexioui.topappbar.CollapsibleTopAppBarDefaults
import com.haooz.nexioui.topappbar.SharedScrollBehavior
import com.haooz.nexioui.topappbar.collapsibleTopInset
import com.haooz.nexioui.window.isTabletWidth
import com.haooz.nexioui.overlaydialog.OverlayDialog
import com.haooz.nexioui.arrowpreference.ArrowPreference
import com.haooz.nexioui.theme.NexioTheme
import com.haooz.nexioui.scrollhaptic.scrollEndHaptic
import com.haooz.nexioui.scrolledge.scrollEdge

/** Exports the selected schedule using the platform's supported destinations. */
@Composable
fun ScheduleExportScreen(
    scrollBehavior: SharedScrollBehavior? = null,
    scheduleViewModel: ScheduleViewModel = scheduleViewModel(),
    liquidGlassBackdrop: com.haooz.softglass.backdrop.GlassBackdrop? = null,
    scheduleFileController: ScheduleFileController = NoopScheduleFileController,
    /** 口令分享导出（上传 + 出图 + 系统分享，Android 专有，宿主注入）。 */
    onShareSchedule: (scheduleName: String, onSharingChanged: (Boolean) -> Unit) -> Unit = { _, _ -> },
    /** 导出到手环（Android 专有；未连接/不支持时返回 null） */
    onExportToWearable: suspend (scheduleName: String) -> String? = { null },
    /** 导出到手表（蓝牙）：扫描 + 分片推送，宿主注入；未注入的平台走占位实现 */
    watchSyncController: WatchSyncController = NoopWatchSyncController,
    /** 同步到系统日历（Android 专有；未实现的平台保持默认值 → 点按只提示不支持） */
    onSyncToCalendar: suspend (scheduleName: String) -> CalendarSyncResult = { CalendarSyncResult.Unsupported },
    /** 是否展示「口令分享导出」（需要出图 + 系统分享能力）。 */
    showShareCodeExport: Boolean = true,
    /** 是否展示「同步到日历」（需要系统日历写入能力）。 */
    showCalendarSync: Boolean = true,
    /** 是否展示「导出到手环」（Android 专有推送通道）。 */
    showWearableExport: Boolean = true,
    /** 是否展示「导出到安卓手表」（Android 专有蓝牙通道）。 */
    showWatchExport: Boolean = true,
) {
    val hapticFeedback = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val isTablet = isTabletWidth()
    val tabletHorizontalPadding = if (isTablet) 20.dp else 16.dp

    val scheduleNames by scheduleViewModel.scheduleNames.collectAsState()
    val currentScheduleName by scheduleViewModel.currentScheduleName.collectAsState()
    var selectedExportSchedule by remember { mutableStateOf(currentScheduleName) }

    var showShareExportConfirmDialog by remember { mutableStateOf(false) }
    var isSharingExport by remember { mutableStateOf(false) }
    // 导出到手表：面板常驻挂载（靠 show 驱动），发送途中切走也不会中断传输
    var showWatchSyncSheet by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {}
    ) { paddingValues ->
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
                .scrollEdge(listState, scrollBehavior)
                .scrollEndHaptic(hapticFeedbackType = HapticFeedbackType.TextHandleMove)
                .collapsibleTopInset(scrollBehavior)
                .then(
                    scrollBehavior?.let { Modifier.nestedScroll(it.nestedScrollConnection) } ?: Modifier
                ),
            contentPadding = PaddingValues(
                start = tabletHorizontalPadding,
                end = tabletHorizontalPadding,
                top = paddingValues.calculateTopPadding() + CollapsibleTopAppBarDefaults.CollapsedHeight +
                    pageTopExtra(isTablet, hasSmallTitle = true),
                bottom = 60.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SmallTitle(
                    text = BackupStr.exportSchedule(),
                )
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(0.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        CardExpand(visible = scheduleNames.isNotEmpty()) {
                            OptionDropdownMenu(
                                title = BackupStr.selectSchedule(),
                                entries = listOf(
                                    DropdownEntry(
                                        items = scheduleNames.map { name ->
                                            DropdownItem(
                                                text = name,
                                                selected = selectedExportSchedule == name,
                                                onClick = { selectedExportSchedule = name }
                                            )
                                        }
                                    )
                                ),
                                collapseOnSelection = true,
                                liquidGlassBackdrop = liquidGlassBackdrop,
                            )
                        }
                        CardExpand(visible = scheduleNames.isEmpty()) {
                            Text(
                                text = BackupStr.noScheduleForExport(),
                                modifier = Modifier.padding(16.dp),
                                color = NexioTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            }

            item {
                SmallTitle(
                    text = BackupStr.exportFormat(),
                )
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(0.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ArrowPreference(
                            title = BackupStr.jsonExport(),
                            summary = BackupStr.jsonExportSummary(),
                            onClick = {
                                val json = buildExportJson(selectedExportSchedule)
                                if (json != null) {
                                    scheduleFileController.saveTextFile(
                                        fileName = "${selectedExportSchedule}.json",
                                        mimeType = "application/json",
                                        content = json,
                                    )
                                }
                            }
                        )
                        ArrowPreference(
                            title = BackupStr.icsExport(),
                            summary = BackupStr.icsExportSummary(),
                            onClick = {
                                val ics = buildExportIcs(selectedExportSchedule)
                                if (ics != null) {
                                    scheduleFileController.saveTextFile(
                                        fileName = "${selectedExportSchedule}.ics",
                                        mimeType = "text/calendar",
                                        content = ics,
                                    )
                                }
                            }
                        )
                        if (showShareCodeExport) {
                            ArrowPreference(
                                title = BackupStr.shareCodeExport(),
                                summary = BackupStr.shareCodeExportSummary(),
                                holdDownState = showShareExportConfirmDialog,
                                onClick = {
                                    if (selectedExportSchedule.isBlank()) {
                                        showToast(BackupStr.selectScheduleToShareFirst())
                                    } else if (!isSharingExport) {
                                        showShareExportConfirmDialog = true
                                    }
                                }
                            )
                        }
                    }
                }
            }
            if (showCalendarSync || showWearableExport || showWatchExport) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(0.dp)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (showCalendarSync) {
                                ArrowPreference(
                                    title = BackupStr.syncToCalendar(),
                                    summary = BackupStr.syncToCalendarSummary(),
                                    onClick = {
                                        if (selectedExportSchedule.isBlank()) {
                                            showToast(BackupStr.selectScheduleToShareFirst())
                                        } else {
                                            scope.launch {
                                                val result = onSyncToCalendar(selectedExportSchedule)
                                                val message = when (result) {
                                                    is CalendarSyncResult.Success ->
                                                        BackupStr.calendarSyncSuccessN(result.count)
                                                    CalendarSyncResult.PermissionDenied ->
                                                        BackupStr.calendarPermissionDenied()
                                                    CalendarSyncResult.NoWritableCalendar ->
                                                        BackupStr.calendarNoWritable()
                                                    CalendarSyncResult.Failed ->
                                                        BackupStr.calendarSyncFailed()
                                                    CalendarSyncResult.Unsupported ->
                                                        BackupStr.platformNotSupportedN(BackupStr.syncToCalendar())
                                                }
                                                showToast(message, longDuration = true)
                                            }
                                        }
                                    }
                                )
                            }
                            if (showWearableExport) {
                                ArrowPreference(
                                    title = BackupStr.exportToWearable(),
                                    summary = BackupStr.exportToWearableSummary(),
                                    onClick = {
                                        scope.launch {
                                            val path = onExportToWearable(selectedExportSchedule)
                                            if (path != null) {
                                                showToast(BackupStr.wearableExportSuccessN(path), longDuration = true)
                                            } else {
                                                showToast(BackupStr.wearableExportFailed())
                                            }
                                        }
                                    }
                                )
                            }
                            if (showWatchExport) {
                                ArrowPreference(
                                    title = BackupStr.exportToWatch(),
                                    summary = BackupStr.exportToWatchSummary(),
                                    onClick = {
                                        if (selectedExportSchedule.isBlank()) {
                                            showToast(BackupStr.selectScheduleToShareFirst())
                                        } else {
                                            showWatchSyncSheet = true
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

        }
    }

    // 导出到手表：蓝牙扫描 + 分片推送。常驻挂载，关闭只切 show，避免传输被组合销毁打断
    WatchSyncSheet(
        show = showWatchSyncSheet,
        scheduleName = selectedExportSchedule,
        controller = watchSyncController,
        onDismiss = { showWatchSyncSheet = false },
        liquidGlassBackdrop = liquidGlassBackdrop,
    )

    // 始终挂载、靠 show 驱动：避免 if 卸载导致关闭无退出动画
    OverlayDialog(
        title = BackupStr.shareCodeExport(),
        summary = BackupStr.shareExportConfirmSummaryN(selectedExportSchedule),
        show = showShareExportConfirmDialog,
        liquidGlassBackdrop = liquidGlassBackdrop,
        onDismissRequest = {
            if (!isSharingExport) {
                showShareExportConfirmDialog = false
            }
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FlatTextButton(
                text = CommonStr.cancel(),
                onClick = {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.Confirm)
                    showShareExportConfirmDialog = false
                },
                modifier = Modifier.weight(1f)
            )
            FlatTextButton(
                text = if (isSharingExport) BackupStr.sharing() else BackupStr.confirmShare(),
                onClick = {
                    if (isSharingExport) return@FlatTextButton
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.Confirm)
                    val name = selectedExportSchedule
                    showShareExportConfirmDialog = false
                    // 上传 + 出图 + 系统分享全是 Android 专有能力，宿主注入
                    onShareSchedule(name) { isSharingExport = it }
                },
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.weight(1f)
            )
        }
    }

}

private fun buildExportJson(scheduleName: String): String? {
    val repository = CourseRepository()
    val data = buildShareScheduleMap(repository, scheduleName)
    if (data == null) {
        showToast(BackupStr.exportEmptyScheduleN(scheduleName))
        return null
    }
    return encodeBackupJson(data)
}

internal fun icsDatesForCourse(
    course: Course,
    semesterStartDate: LocalDate,
    rules: List<TeachingWeekReorganizationRule>,
): List<Pair<Int, LocalDate>> {
    val weeks = course.selectedWeeks.ifEmpty { (course.startWeek..course.endWeek).toList() }
    return weeks.asSequence().filter { course.isActiveInWeek(it) }.mapNotNull { week ->
        TeachingWeekReorganization.dateForPosition(semesterStartDate, week, course.dayOfWeek, rules)
            ?.let { week to it }
    }.toList()
}

internal fun icsEffectiveDatesForCourse(
    course: Course,
    semesterStartDate: LocalDate,
    rules: List<TeachingWeekReorganizationRule>,
    entriesByYear: Map<Int, List<HolidayEntry>>,
    exclusion: HolidayEndCourseExclusion,
    sectionTimes: Map<Int, String>,
    sectionCount: Int,
    totalWeeks: Int,
    lastWeekWithCourses: Int,
    beforeExclusion: HolidayBeforeCourseExclusion = HolidayBeforeCourseExclusion(),
): List<Pair<Int, LocalDate>> {
    val candidates = (icsDatesForCourse(course, semesterStartDate, rules).map { it.second } +
        entriesByYear.values.flatten().asSequence()
            .filter { it.type == HolidayManager.TYPE_WORKSWAP }
            .mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }
            .toList()).distinct().sorted()
    return candidates.mapNotNull { date ->
        val position = TeachingWeekReorganization.mapDate(semesterStartDate, date, rules)
        val swap = HolidayManager.entriesForDate(entriesByYear, date)
            .firstOrNull { it.type == HolidayManager.TYPE_WORKSWAP }
        // 调休跟随的是绝对日期，按当前课表换算 (周次, 星期)；老数据无 followDate 才回退
        val followDate = swap?.followLocalDate()
        val followPosition = followDate?.let {
            TeachingWeekReorganization.mapDate(semesterStartDate, it, rules)
        }
        val weekday = followPosition?.weekday
            ?: swap?.followWeekday?.takeIf { it in 1..7 }
            // Native 上 kotlinx-datetime 自带枚举只有 isoDayNumber 扩展。
            // 两者语义相同（1=周一…7=周日），但只有 isoDayNumber 跨平台。
            ?: followDate?.dayOfWeek?.isoDayNumber
            ?: position.weekday
        val week = (followPosition?.week
            ?: swap?.followWeek?.takeIf { it > 0 }?.toLong()
            ?: position.week)
            .takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt() ?: return@mapNotNull null
        val allowed = DayScheduleResolver.canResolveCourseCandidates(
            position, swap, week, totalWeeks, lastWeekWithCourses,
        ) && weekday == course.dayOfWeek && course.isActiveInWeek(week)
        val resolution = HolidayCourseExclusion.resolveDayCourses(
            entriesByYear = entriesByYear,
            date = date,
            exclusion = exclusion,
            beforeExclusion = beforeExclusion,
            candidates = { if (allowed) listOf(course) else emptyList() },
            sectionTimes = { sectionTimes },
            sectionCount = { sectionCount },
        )
        (week to date).takeIf { resolution.courses.isNotEmpty() }
    }
}

internal fun icsEventUid(courseId: String, teachingWeek: Int, date: LocalDate): String =
    "$courseId-$teachingWeek-${date.toString().replace("-", "")}@nexio-schedule"

/** 一条待写进系统日历的课程事件；时间按「生效日 + 节次」算好，与 ICS 导出同源。 */
data class ScheduleCalendarEvent(
    val uid: String,
    val title: String,
    val location: String,
    val description: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    /** 原始教室/教师：LOCATION 那一个字段塞不下「教室本身带空格」的情况，
     *  ICS 导出时会另写 X-NEXIO-* 扩展属性，导入侧优先读它们。 */
    val classroom: String = "",
    val teacher: String = "",
    /** 自定义时间的课（不按节次走）。ICS 里节次信息会丢，必须单独带出去，
     *  否则再导入时会退化成「按时间映射节次」，跨午夜课尤其会算错。 */
    val customStartTime: String? = null,
    val customEndTime: String? = null,
)

/** 「同步到日历」的结果。未实现的平台恒为 [Unsupported]。 */
sealed interface CalendarSyncResult {
    /** 写入条数（已存在而跳过的也算成功）。 */
    data class Success(val count: Int) : CalendarSyncResult
    data object PermissionDenied : CalendarSyncResult
    data object NoWritableCalendar : CalendarSyncResult
    data object Failed : CalendarSyncResult
    data object Unsupported : CalendarSyncResult
}

/**
 * 把某张课表展开成逐节课的事件列表；课表为空时弹 toast 并返回 null。
 *
 * [buildExportIcs] 和宿主的「同步到日历」都走这里，时间口径只有一份。
 * 节次时间可能越界（如 24:00），`LocalTime` 入参越界会抛异常，故夹取到 23:59。
 */
fun buildScheduleCalendarEvents(scheduleName: String): List<ScheduleCalendarEvent>? {
    val repository = CourseRepository()
    val courses = repository.getCoursesForSchedule(scheduleName)
    if (courses.isEmpty()) {
        showToast(BackupStr.exportEmptyScheduleN(scheduleName))
        return null
    }

    val sectionTimes = repository.getSectionTimes(scheduleName)
    val semesterStartDate = LocalDate.parse(repository.getClassStartTime(scheduleName).replace('/', '-'))
    val rules = repository.getTeachingWeekReorganizations(scheduleName)
    val holidayEntries = HolidayManager.loadAllByYear()
    val holidayExclusion = HolidayManager.loadEndCourseExclusion()
    val holidayBeforeExclusion =
        HolidayManager.loadBeforeCourseExclusion()
    val sectionCount = repository.getMorningSections(scheduleName) +
        repository.getAfternoonSections(scheduleName) + repository.getEveningSections(scheduleName)
    val lastWeekWithCourses = courses.maxOfOrNull {
        it.selectedWeeks.maxOrNull() ?: it.endWeek
    } ?: 0

    val events = ArrayList<ScheduleCalendarEvent>(courses.size * 8)
    for (course in courses) {
        val startSectionTime = course.getEffectiveStartTime(sectionTimes) ?: continue
        val endSectionTime = course.getEffectiveEndTime(sectionTimes) ?: continue

        val startHour = startSectionTime.substringBefore("-").substringBefore(":").toIntOrNull() ?: 8
        val startMinute = startSectionTime.substringBefore("-").substringAfter(":").toIntOrNull() ?: 0
        val endHour = endSectionTime.substringAfter("-").substringBefore(":").toIntOrNull() ?: 9
        val endMinute = endSectionTime.substringAfter("-").substringAfter(":").toIntOrNull() ?: 0

        // 为每个周次生成独立事件（避免非连续周的 RRULE 问题）
        for ((week, actualDate) in icsEffectiveDatesForCourse(
            course, semesterStartDate, rules, holidayEntries, holidayExclusion,
            sectionTimes, sectionCount, repository.getTotalWeeks(scheduleName), lastWeekWithCourses,
            holidayBeforeExclusion,
        )) {
            val startTime = LocalTime(startHour.coerceIn(0, 23), startMinute.coerceIn(0, 59), 0)
            val endTime = LocalTime(endHour.coerceIn(0, 23), endMinute.coerceIn(0, 59), 0)
            // 跨午夜课（23:00-00:30）：DTEND 必须落到次日。否则 ICS 里 end < start，
            // 日历侧显示 0/负时长；再导回本 App 还会撞 endMinutes > startMinutes 断言，
            // 导致整份 ICS 导入失败。
            val crossesMidnight = endTime <= startTime
            events += ScheduleCalendarEvent(
                uid = icsEventUid(course.id, week, actualDate),
                title = course.name,
                // LOCATION 的兼容约定见 IcsCodec 的解析：前导空格 = 仅教师；
                // 尾随/无空格 = 仅教室；中间空格 = 教室 + 教师。
                location = when {
                    course.classroom.isNotBlank() && course.teacher.isNotBlank() ->
                        "${course.classroom} ${course.teacher}"
                    course.classroom.isNotBlank() -> course.classroom
                    course.teacher.isNotBlank() -> " ${course.teacher}"
                    else -> ""
                },
                description = CommonStr.weekN(week),
                start = LocalDateTime(actualDate, startTime),
                end = LocalDateTime(
                    if (crossesMidnight) actualDate.plusDays(1) else actualDate,
                    endTime,
                ),
                classroom = course.classroom,
                teacher = course.teacher,
                customStartTime = course.customStartTime.takeIf { course.hasValidCustomTime() },
                customEndTime = course.customEndTime.takeIf { course.hasValidCustomTime() },
            )
        }
    }
    return events
}

/** 组装 ICS 文本（`DTSTART/DTEND` 用 [LocalDateTime] + [formatIcsTimestamp]）。 */
private fun buildExportIcs(scheduleName: String): String? {
    val events = buildScheduleCalendarEvents(scheduleName) ?: return null

    return buildString {
        appendLine("BEGIN:VCALENDAR")
        appendLine("VERSION:2.0")
        appendLine("PRODID:-//Nexio Schedule//Course Schedule//CN")
        appendLine("CALSCALE:GREGORIAN")
        appendLine("METHOD:PUBLISH")

        for ((uid, title, location, description, start, end, classroom, teacher, customStartTime, customEndTime) in events) {
            appendLine("BEGIN:VEVENT")
            appendLine("UID:$uid")
            appendLine("DTSTART:${start.formatIcsTimestamp()}")
            appendLine("DTEND:${end.formatIcsTimestamp()}")
            appendLine("RRULE:FREQ=WEEKLY;COUNT=1")
            appendLine("SUMMARY:$title")
            if (location.isNotBlank()) appendLine("LOCATION:$location")
            // 扩展属性：LOCATION 一个字段表达不了「教室本身含空格」，这里带上原值，
            // 导入侧优先用它们。别的日历 App 会忽略 X- 前缀属性。
            if (classroom.isNotBlank()) appendLine("X-NEXIO-CLASSROOM:$classroom")
            if (teacher.isNotBlank()) appendLine("X-NEXIO-TEACHER:$teacher")
            // 自定义时间的课：节次信息在 ICS 里不存在，不单独带出去的话再导入会退化成
            // 「按钟点映射节次」，跨午夜课（DTEND 在次日）更是直接对不上。
            if (!customStartTime.isNullOrBlank() && !customEndTime.isNullOrBlank()) {
                appendLine("X-NEXIO-CUSTOM-START:$customStartTime")
                appendLine("X-NEXIO-CUSTOM-END:$customEndTime")
            }
            appendLine("DESCRIPTION:$description")
            appendLine("END:VEVENT")
        }

        appendLine("END:VCALENDAR")
    }
}
