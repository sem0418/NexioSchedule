package com.haooz.chedule.ui.web

import com.haooz.chedule.uishared.resources.Res

/** The authenticated school timetable is parsed by the packaged Zhengfang adapter. */
object CampusEduImport {
    const val loginUrl = "https://jwgl.cdysxy.com/xtgl/login_slogin.html"

    suspend fun readScript(): String =
        Res.readBytes("files/eduimport/zhengfang.js").decodeToString()
}
