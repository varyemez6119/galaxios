package com.sinyalpusula.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi

/**
 * Durum çubuğunda yazan ağ (5G, 4G+) ile telefonun gerçekte bağlı olduğu ağ farklı olabilir.
 * Örneğin "5G" yazarken telefon 4G'ye bağlı olup 5G'yi ek hat olarak kullanıyor olabilir (NSA).
 */
class NetStatus(private val context: Context) {

    private val tm = context.getSystemService(TelephonyManager::class.java)
    private var callback: Any? = null

    /** [onChange]'e kısa açıklama gider: "4G+ (taşıyıcı birleştirme)", "5G NSA" vb.; özel durum yoksa null. */
    fun start(onChange: (String?) -> Unit) {
        if (Build.VERSION.SDK_INT < 31 || callback != null) return
        runCatching { register(onChange) }
    }

    @RequiresApi(31)
    @SuppressLint("MissingPermission")
    private fun register(onChange: (String?) -> Unit) {
        val cb = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
            override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) { onChange(describe(info)) }
        }
        tm.registerTelephonyCallback(context.mainExecutor, cb)
        callback = cb
    }

    fun stop() {
        if (Build.VERSION.SDK_INT >= 31) (callback as? TelephonyCallback)?.let { runCatching { tm.unregisterTelephonyCallback(it) } }
        callback = null
    }

    companion object {
        fun describe(info: TelephonyDisplayInfo): String? {
            if (info.networkType == TelephonyManager.NETWORK_TYPE_NR) return "5G SA (doğrudan 5G)"
            return when (info.overrideNetworkType) {
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA -> "4G+ (taşıyıcı birleştirme)"
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "4.5G"
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA -> "5G NSA (4G'ye bağlı + 5G)"
                @Suppress("DEPRECATION") TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE,
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5G+ (4G'ye bağlı + hızlı 5G)"
                else -> null
            }
        }

        /** Etkin SIM'ler: (abonelik no, yuva, ad). Tek SIM'de tek eleman. */
        @SuppressLint("MissingPermission")
        fun activeSims(context: Context): List<Triple<Int, Int, String>> = runCatching {
            if (Build.VERSION.SDK_INT < 22) return emptyList()
            val sm = context.getSystemService(SubscriptionManager::class.java)
            sm.activeSubscriptionInfoList.orEmpty().map { Triple(it.subscriptionId, it.simSlotIndex, it.displayName?.toString() ?: "SIM ${it.simSlotIndex + 1}") }
        }.getOrDefault(emptyList())

        /** Veri için kullanılan SIM'in abonelik numarası. */
        fun dataSubId(): Int = if (Build.VERSION.SDK_INT >= 24) SubscriptionManager.getDefaultDataSubscriptionId() else -1
    }
}
