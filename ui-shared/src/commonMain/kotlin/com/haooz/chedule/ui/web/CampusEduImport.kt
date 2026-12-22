package com.haooz.chedule.ui.web

import com.haooz.chedule.uishared.resources.Res

/** The authenticated school timetable is parsed by the packaged Zhengfang adapter. */
object CampusEduImport {
    const val scheduleUrl = "https://jwgl.cdysxy.com/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default"

    suspend fun readScript(): String =
        Res.readBytes("files/eduimport/zhengfang.js").decodeToString()
}
