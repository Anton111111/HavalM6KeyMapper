package com.anton111111.haval.m6.keymapper.service

import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import org.json.JSONObject

/**
 * Reads the head unit state that the stock com.adayo.service.keyevent uses to switch on its own
 * key levels (SourceMonitor): the "adayo.shareinfo" share data. While one of those levels is
 * active, KeyEventService decides about the buttons instead of our level.
 */
internal class ShareInfoClient {
    /** SourceMonitor.isCalling(): the current audio source is a phone call. */
    fun isCalling(): Boolean =
        readJson(SHARE_INFO_SOURCE)?.optString("AudioID") in CALL_AUDIO_SOURCES

    /** SourceMonitor.isCameraRunning(): the rear view camera is shown. */
    fun isCameraRunning(): Boolean =
        readJson(SHARE_INFO_BACK_CAR)?.optBoolean("backCarState", false) ?: false

    private fun readJson(dataType: Int): JSONObject? =
        getShareData(dataType)?.let(::JSONObject)

    private fun getShareData(dataType: Int): String? {
        val binder = serviceBinder()
        if (!binder.isBinderAlive) throw RemoteException("Share info Binder is dead")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(dataType)
            if (!binder.transact(TRANSACTION_GET_SHARE_DATA, data, reply, 0)) {
                throw RemoteException("Share info service rejected getShareData($dataType)")
            }
            reply.readException()
            return reply.readString()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun serviceBinder(): IBinder {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val getService = serviceManager.getDeclaredMethod("getService", String::class.java)
        return getService.invoke(null, SERVICE_NAME) as? IBinder
            ?: throw RemoteException("Share info service '$SERVICE_NAME' is unavailable")
    }

    private companion object {
        const val SERVICE_NAME = "adayo.shareinfo"
        const val DESCRIPTOR = "com.adayo.proxy.share.aidl.IShareDataInterfaceAIDL"
        const val TRANSACTION_GET_SHARE_DATA = 4
        const val SHARE_INFO_SOURCE = 14
        const val SHARE_INFO_BACK_CAR = 16
        val CALL_AUDIO_SOURCES = setOf("ADAYO_SOURCE_BT_PHONE", "ADAYO_SOURCE_CALLCENTER")
    }
}
