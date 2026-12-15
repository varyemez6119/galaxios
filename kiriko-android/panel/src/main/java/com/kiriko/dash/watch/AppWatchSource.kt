package com.kiriko.dash.watch

import android.content.Context
import com.kiriko.dash.PanelWatch

/** Watch link source; Panel's readings live next to CarBus in [PanelWatch]. */
internal object AppWatchSource {
    fun ensure(context: Context) = PanelWatch.ensure(context)
}
