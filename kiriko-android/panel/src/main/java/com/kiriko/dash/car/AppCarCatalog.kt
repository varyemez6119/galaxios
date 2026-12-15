package com.kiriko.dash.car

import android.content.Context
import com.kiriko.dash.PanelCar

/** Box catalogue for the shared car pages; Panel's items live next to CarBus in [PanelCar]. */
internal object AppCarCatalog {
    fun defaults(): List<CarPage> = PanelCar.defaults()
    fun items(context: Context): List<CarItem> = PanelCar.items(context)
}
