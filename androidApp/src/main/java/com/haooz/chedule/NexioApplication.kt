package com.haooz.chedule

import android.app.Application
import android.widget.Toast
import androidx.compose.ui.graphics.asAndroidBitmap
import com.haooz.chedule.calendar.AgendaCalendarSync
import com.haooz.chedule.data.AndroidWallpaperBackend
import com.haooz.chedule.data.NativePixels
import com.haooz.chedule.data.ScheduleAppearance
import com.haooz.chedule.data.WallpaperStore
import com.haooz.chedule.data.WidgetWallpaperStore
import com.haooz.chedule.data.platform.AgendaCalendarBridge
import com.haooz.chedule.data.platform.AppFiles
import com.haooz.chedule.data.platform.AppInfo
import com.haooz.chedule.data.platform.FileAppFile
import com.haooz.chedule.data.platform.ScheduleEffects
import com.haooz.chedule.data.platform.initDeviceIdentity
import com.haooz.chedule.data.platform.initToast
import com.haooz.chedule.data.repo.CourseRepository
import com.haooz.chedule.data.storage.AndroidSqlStorage
import com.haooz.chedule.data.storage.AppStorage
import com.haooz.chedule.data.storage.CourseStorage
import com.haooz.chedule.data.util.ignoreFailure
import com.haooz.chedule.i18n.AppLanguage
import com.haooz.chedule.i18n.LanguageStore
import com.haooz.chedule.platform.AndroidScheduleEffects
import com.haooz.chedule.reminder.CourseReminderHelper
import com.haooz.chedule.shizuku.ShizukuManager
import com.haooz.chedule.ui.utils.AppMaterialSettings
import com.haooz.chedule.ui.utils.CrashLogHelper
import com.haooz.chedule.ui.utils.FeatureLog
import com.haooz.chedule.ui.utils.PredictiveBackSettings
import com.haooz.chedule.ui.utils.UpdateChecker
import com.haooz.chedule.wearable.WearableScheduleSync
import com.haooz.chedule.widget.WidgetMonetColors
import com.haooz.softglass.glass.SoftGlassBackdropAccelerator
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 应用入口：存储初始化与平台能力接线。
 * 运行时数据统一存放在 `nexio.db`（键值表与课程行表同库同事务），不保留第二套存储。
 */
class NexioApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        // 必须早于任何窗口 / RenderThread 创建，确保清理发生在 HWUI 读取磁盘缓存之前。
        clearHwuiShaderCacheOnAppUpdate()
        // 稳定设备标识要先于统计 / 反馈调用接线（依赖 ContentResolver）。
        initDeviceIdentity(this)
        initStorage()
        UpdateChecker.migrateReleaseSource()
        // 后台冷启动（闹钟、开机广播）不经过 Activity，需要在此提前接上。
        ShizukuManager.init(this)

        initPlatformServices()
        initSoftGlass()
        initWallpaper()

        ScheduleEffects.init(AndroidScheduleEffects(this))
        initUiSettings()
        initLogging()
        WidgetMonetColors.installRefresh(this)

        initWearableSync()
        armReminderAndWidgetChain()
        installAgendaCalendarBridge()
    }

    private fun initStorage() {
        AndroidSqlStorage.init(this)
        AppStorage.init { name -> AndroidSqlStorage.store(name) }
        CourseStorage.install { AndroidSqlStorage.courseRows() }
    }

    private fun initPlatformServices() {
        // 小部件 / 通知在首帧前取词依赖它。
        AppLanguage.init(LanguageStore.load())

        // :core 只认识 showToast 接口；applicationContext 避免 Toast 持有 Activity。
        initToast { message, long ->
            Toast.makeText(
                this,
                message,
                if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
            ).show()
        }

        AppInfo.init(BuildConfig.VERSION_NAME)

        // :core 通过接口读文件和内置资源。
        AppFiles.init(
            root = FileAppFile(filesDir),
            readAsset = { name -> assets.open(name).use { it.readBytes() } },
        )

        // 尽早初始化，主界面首帧需要读取壁纸与卡片参数。
        ScheduleAppearance.init(this)
    }

    private fun initSoftGlass() {
        // 壁纸金字塔本地加速；缺少 so 或调用失败时，库内部自动回退到 Kotlin 实现。
        SoftGlassBackdropAccelerator.pyramidBuilder =
            { pixels, width, height, levelCount, blurRadius ->
                NativePixels.buildBackdropPyramid(pixels, width, height, levelCount, blurRadius)
            }
        // 试装包同样走单次烘焙。逐像素核对会额外运行整套 Kotlin 金字塔。
        SoftGlassBackdropAccelerator.verify = false

        // 壁纸测光直接采样位图内存，省去整图 toPixelMap 拷贝。
        WallpaperStore.lightnessSampler = { image ->
            NativePixels.measureLightness(image.asAndroidBitmap())
        }
    }

    private fun initWallpaper() {
        // WallpaperStore 通过「接口 + 启动注入」委托 AndroidWallpaperBackend。
        val wallpaperBackend = AndroidWallpaperBackend()
        WallpaperStore.backend = wallpaperBackend
        WidgetWallpaperStore.todayTomorrowDefaultAsset = ScheduleAppearance.CAMPUS_WALLPAPER_ASSET

        WallpaperStore.initialLoader = {
            withContext(Dispatchers.IO) {
                ignoreFailure { ScheduleAppearance.installCampusWallpaper() }
                runCatching { wallpaperBackend.loadNow() }.getOrNull()
            }
        }
    }

    private fun initUiSettings() {
        PredictiveBackSettings.enabled = AppStorage.store("app_preferences")
            .getBoolean(PredictiveBackSettings.KEY_PREDICTIVE_BACK_ANIMATION, true)
        AppMaterialSettings.load()
    }

    private fun initLogging() {
        CrashLogHelper.install(this)

        // FeatureLog 已抽到 :core，轨迹记录在此接回 CrashLogHelper；必须在 install 之后。
        FeatureLog.init(
            trace = { feature, event, detail ->
                CrashLogHelper.trace(feature, event, detail)
            },
            recording = { feature, event, detail ->
                CrashLogHelper.traceRecording(feature, event, detail)
            },
            isRecording = { CrashLogHelper.isRecording },
        )
    }

    /** 覆盖安装后的首次启动清理不兼容的 HWUI 着色器缓存。 */
    private fun clearHwuiShaderCacheOnAppUpdate() {
        ignoreFailure {
            val info = packageManager.getPackageInfo(packageName, 0)
            val token = "${info.versionName}#${info.versionCode}#${info.lastUpdateTime}"
            val deviceContext = createDeviceProtectedStorageContext()
            val prefs = deviceContext.getSharedPreferences(HWUI_CACHE_PREFS, MODE_PRIVATE)
            val cacheDirs = listOf(deviceContext.cacheDir, cacheDir).distinct()
            if (prefs.getString(KEY_HWUI_CACHE_TOKEN, null) != token) {
                cacheDirs.forEach { dir ->
                    HWUI_SHADER_CACHE_FILES.forEach { name ->
                        runCatching { File(dir, name).delete() }
                    }
                }
                prefs.edit().putString(KEY_HWUI_CACHE_TOKEN, token).apply()
            }
        }
    }

    /**
     * 日程与系统日历的桥接。
     *
     * 权限检查可在此完成；权限请求留在 MainActivity（需要 Activity 级 ActivityResultLauncher）。
     */
    private fun installAgendaCalendarBridge() {
        val app = this
        AgendaCalendarBridge.supported = true
        AgendaCalendarBridge.hasPermission = { AgendaCalendarSync.hasPermission(app) }
        AgendaCalendarBridge.upsertEvent = { item -> AgendaCalendarSync.upsert(app, item) }
        AgendaCalendarBridge.deleteEvent = { id -> AgendaCalendarSync.delete(app, id) }
        AgendaCalendarBridge.clearAllEvents = { AgendaCalendarSync.clearAll(app) }
    }

    /** 手表课表推送：启动时注册，课程变更后触发同步。 */
    private fun initWearableSync() {
        ignoreFailure {
            WearableScheduleSync.init(this)
            CourseRepository.getInstance().addCourseChangedListener { _, _ ->
                WearableScheduleSync.onScheduleChanged("course-change")
            }
        }
    }

    /**
     * 后台兜底排上提醒闹钟与小组件刷新链。
     *
     * 该链原本只在 MainActivity 或系统广播中注册；桌面组件、后台接收器等非 Activity 入口拉起进程时
     * 不会重建。这里在 IO 线程幂等重排，保证未打开 App 时小组件也能按时刷新。
     */
    private fun armReminderAndWidgetChain() {
        CoroutineScope(Dispatchers.IO).launch {
            ignoreFailure { CourseReminderHelper.startReminderService(applicationContext) }
            cleanupTransientFiles()
        }
    }

    /** 串行清理过期文件，避免启动时另起一条与课表读盘并发的任务。 */
    private fun cleanupTransientFiles() {
        ignoreFailure {
            val now = System.currentTimeMillis()
            File(cacheDir, "share").listFiles()?.forEach { file ->
                val expired = now - file.lastModified() > DAY_MS
                if (file.isFile && file.name.startsWith("share_") && expired) {
                    file.delete()
                }
            }
            UpdateChecker.cleanupTransientApks(this)
        }
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val HWUI_CACHE_PREFS = "hwui_shader_cache_reset"
        const val KEY_HWUI_CACHE_TOKEN = "cleared_for_version"

        /** HWUI 写入 cacheDir 的着色器 / 管线缓存文件名。 */
        val HWUI_SHADER_CACHE_FILES = arrayOf(
            "com.android.skia.shaders_cache",
            "com.android.skia.pipelines_cache",
        )
    }
}
