package com.haooz.chedule.ui.web

import androidx.compose.runtime.Composable

typealias WebHostFactory = @Composable (WebHostConfig, WebHostEvents) -> WebHost
