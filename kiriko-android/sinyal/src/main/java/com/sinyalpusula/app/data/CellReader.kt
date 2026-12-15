package com.sinyalpusula.app.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellIdentityWcdma
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthWcdma
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.sinyalpusula.app.model.CellRecord
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * TelephonyManager üzerinden bağlı + komşu hücreleri okur ve
 * teknolojiden bağımsız CellRecord listesine çevirir.
 */
class CellReader(private val context: Context, private val subId: Int? = null) {

    private val tm: TelephonyManager =
        (context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).let { base ->
            if (subId != null && Build.VERSION.SDK_INT >= 24) base.createForSubscriptionId(subId) else base
        }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * allCellInfo önbellekteki son değeri verir; timing advance ve sinyal güncel olsun diye
     * Android 10+ telefonda modemden taze ölçüm istenir (en fazla 3 sn beklenir).
     */
    @SuppressLint("MissingPermission")
    suspend fun read(): List<CellRecord> {
        if (!hasPermission()) return emptyList()
        val infos: List<CellInfo> = try {
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) withTimeoutOrNull(3000) { fresh() } else null)
                // Belirli bir SIM sorulduysa ortak listeye düşme: iki SIM'in hücreleri karışır
                ?: (if (subId != null) emptyList() else tm.allCellInfo) ?: emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
        // Bağlı hücre önce gelsin
        return infos.mapNotNull { parse(it) }
            .sortedByDescending { it.isServing }
    }

    @SuppressLint("MissingPermission")
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun fresh(): List<CellInfo> = suspendCancellableCoroutine { cont ->
        tm.requestCellInfoUpdate(context.mainExecutor, object : TelephonyManager.CellInfoCallback() {
            override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                if (cont.isActive) cont.resume(cellInfo)
            }

            override fun onError(errorCode: Int, detail: Throwable?) {
                if (cont.isActive) cont.resume(if (subId != null) emptyList() else tm.allCellInfo ?: emptyList())
            }
        })
    }

    private fun parse(info: CellInfo): CellRecord? = when (info) {
        is CellInfoLte -> parseLte(info)
        is CellInfoWcdma -> parseWcdma(info)
        is CellInfoGsm -> parseGsm(info)
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && info is CellInfoNr) {
            parseNr(info)
        } else null
    }

    private fun parseLte(info: CellInfoLte): CellRecord {
        val id: CellIdentityLte = info.cellIdentity
        val ss: CellSignalStrengthLte = info.cellSignalStrength
        return CellRecord(
            tech = "LTE",
            isServing = info.isRegistered,
            mcc = mcc(id),
            mnc = mnc(id),
            lacTac = id.tac.orNull(),
            cid = id.ci.toLongOrNull(),
            pci = id.pci.orNull(),
            arfcn = id.earfcn.orNull(),
            dbm = ss.dbm,
            rsrp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ss.rsrp.orNull() else null,
            rsrq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ss.rsrq.orNull() else null,
            // 0 gelen değer çoğu modemde "ölçüm yok" demek; kullanılmaz.
            // LTE TA birimi 16·Ts: ışık hızıyla gidiş-dönüşün yarısı ≈ 78,12 m
            taMeters = ss.timingAdvance.orNull()?.takeIf { it in 1..1282 }?.let { (it * LTE_TA_M).toInt() },
            taStepMeters = LTE_TA_M.toInt(),
            sinr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ss.rssnr.orNull()?.takeIf { it in -30..40 } else null,
        )
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun parseNr(info: CellInfoNr): CellRecord {
        val id = info.cellIdentity as CellIdentityNr
        val ss = info.cellSignalStrength as CellSignalStrengthNr
        return CellRecord(
            tech = "5G NR",
            isServing = info.isRegistered,
            mcc = id.mccString,
            mnc = id.mncString,
            lacTac = id.tac.orNull(),
            cid = if (id.nci == Long.MAX_VALUE) null else id.nci,
            pci = id.pci.orNull(),
            arfcn = id.nrarfcn.orNull(),
            dbm = ss.dbm,
            rsrp = ss.ssRsrp.orNull(),
            rsrq = ss.ssRsrq.orNull(),
            // NR: gidiş-dönüş süresi mikrosaniye; 1 µs ≈ 150 m
            taMeters = if (Build.VERSION.SDK_INT >= 34) ss.timingAdvanceMicros.orNull()?.takeIf { it > 0 }?.let { it * 150 } else null,
            taStepMeters = 150,
            sinr = ss.ssSinr.orNull()?.takeIf { it in -30..40 },
        )
    }

    private fun parseWcdma(info: CellInfoWcdma): CellRecord {
        val id: CellIdentityWcdma = info.cellIdentity
        val ss: CellSignalStrengthWcdma = info.cellSignalStrength
        return CellRecord(
            tech = "WCDMA",
            isServing = info.isRegistered,
            mcc = mcc(id),
            mnc = mnc(id),
            lacTac = id.lac.orNull(),
            cid = id.cid.toLongOrNull(),
            pci = id.psc.orNull(),
            arfcn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) id.uarfcn.orNull() else null,
            dbm = ss.dbm,
        )
    }

    private fun parseGsm(info: CellInfoGsm): CellRecord {
        val id: CellIdentityGsm = info.cellIdentity
        val ss: CellSignalStrengthGsm = info.cellSignalStrength
        return CellRecord(
            tech = "GSM",
            isServing = info.isRegistered,
            mcc = mcc(id),
            mnc = mnc(id),
            lacTac = id.lac.orNull(),
            cid = id.cid.toLongOrNull(),
            pci = null,
            arfcn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) id.arfcn.orNull() else null,
            dbm = ss.dbm,
            // GSM TA birimi bir bit süresi ≈ 553,5 m
            taMeters = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ss.timingAdvance.orNull()?.takeIf { it in 1..219 }?.let { (it * 553.5).toInt() } else null,
            taStepMeters = 553,
        )
    }

    // --- MCC / MNC yardımcıları (API 28'de String'e geçti) ---

    private fun mcc(id: CellIdentityLte): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString
        else id.mcc.toMccString()

    private fun mnc(id: CellIdentityLte): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString
        else id.mnc.toMncString()

    private fun mcc(id: CellIdentityWcdma): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString
        else id.mcc.toMccString()

    private fun mnc(id: CellIdentityWcdma): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString
        else id.mnc.toMncString()

    private fun mcc(id: CellIdentityGsm): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString
        else id.mcc.toMccString()

    private fun mnc(id: CellIdentityGsm): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString
        else id.mnc.toMncString()
}

private const val LTE_TA_M = 78.12

private fun Int.orNull(): Int? =
    if (this == Int.MAX_VALUE || this == CellInfo.UNAVAILABLE) null else this

private fun Int.toLongOrNull(): Long? =
    if (this == Int.MAX_VALUE || this == CellInfo.UNAVAILABLE) null else this.toLong()

@Suppress("DEPRECATION")
private fun Int.toMccString(): String? =
    if (this == Int.MAX_VALUE) null else this.toString().padStart(3, '0')

@Suppress("DEPRECATION")
private fun Int.toMncString(): String? =
    if (this == Int.MAX_VALUE) null else this.toString().padStart(2, '0')
