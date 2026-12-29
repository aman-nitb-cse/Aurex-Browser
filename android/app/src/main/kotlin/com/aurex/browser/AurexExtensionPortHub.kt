package com.aurex.browser

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Bidirectional `chrome.runtime.connect` Port Hub & Runtime Message Bus
 * for MV3/MV2 WebExtensions.
 *
 * Bridges persistent message ports and runtime broadcasts between:
 *  - Extension Popup WebView (`source = "popup"`)
 *  - Extension Options / Full-Tab Pages (`source = "page"`)
 *  - Content Scripts in active tabs (`source = "content"`)
 *  - Off-screen Background Host (`AurexExtensionBackgroundHost`)
 */
object AurexExtensionPortHub {

    interface ClientEndpoint {
        fun deliverPortMessage(portId: String, msgJson: String)
        fun deliverPortDisconnect(portId: String)
    }

    interface RuntimeMessageClient {
        fun deliverRuntimeBroadcast(msgJson: String)
    }

    private data class PortRecord(
        val extId: String,
        val portId: String,
        val portName: String,
        val source: String,
        val client: ClientEndpoint
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ports = ConcurrentHashMap<String, PortRecord>()
    private val runtimeClients = ConcurrentHashMap<String, CopyOnWriteArrayList<RuntimeMessageClient>>()

    fun registerRuntimeClient(extId: String, client: RuntimeMessageClient) {
        if (extId.isEmpty()) return
        runtimeClients.getOrPut(extId) { CopyOnWriteArrayList() }.addIfAbsent(client)
    }

    fun unregisterRuntimeClient(extId: String, client: RuntimeMessageClient) {
        runtimeClients[extId]?.remove(client)
    }

    fun broadcastFromBackground(extId: String, msgJson: String) {
        val list = runtimeClients[extId] ?: return
        for (client in list) {
            mainHandler.post {
                runCatching { client.deliverRuntimeBroadcast(msgJson) }
            }
        }
    }

    fun openPort(
        extId: String,
        portId: String,
        portName: String,
        source: String,
        senderUrl: String,
        senderTitle: String,
        senderTabId: Int,
        client: ClientEndpoint
    ) {
        if (extId.isEmpty() || portId.isEmpty()) return
        val rec = PortRecord(extId, portId, portName, source, client)
        ports[portId] = rec
        val senderJson = JSONObject().apply {
            put("id", extId)
            put("url", senderUrl)
            put("frameId", 0)
            if (source == "content" || senderTabId > 0) {
                put("tab", JSONObject().apply {
                    put("id", if (senderTabId > 0) senderTabId else 1)
                    put("url", senderUrl)
                    put("title", senderTitle)
                    put("active", true)
                    put("windowId", 1)
                })
            }
        }.toString()
        AurexExtensionBackgroundHost.notifyPortConnect(extId, portId, portName, senderJson)
    }

    /**
     * Registers a port opened by the background script via `chrome.tabs.connect(tabId, info)`.
     * Unlike [openPort], this does NOT echo `notifyPortConnect` back to the background script
     * because the background already owns its side of the port in `ports[portId]`.
     */
    fun registerBgInitiatedPort(
        extId: String,
        portId: String,
        portName: String,
        client: ClientEndpoint
    ) {
        if (extId.isEmpty() || portId.isEmpty()) return
        ports[portId] = PortRecord(extId, portId, portName, "tab_connect", client)
    }

    fun postFromClient(portId: String, msgJson: String) {
        val rec = ports[portId] ?: return
        AurexExtensionBackgroundHost.notifyPortMessage(rec.extId, portId, msgJson)
    }

    fun postFromBackground(extId: String, portId: String, msgJson: String) {
        val rec = ports[portId] ?: return
        if (rec.extId != extId) return
        mainHandler.post {
            runCatching { rec.client.deliverPortMessage(portId, msgJson) }
        }
    }

    fun disconnectFromClient(portId: String) {
        val rec = ports.remove(portId) ?: return
        AurexExtensionBackgroundHost.notifyPortDisconnect(rec.extId, portId)
    }

    fun disconnectFromBackground(extId: String, portId: String) {
        val rec = ports.remove(portId) ?: return
        if (rec.extId != extId) return
        mainHandler.post {
            runCatching { rec.client.deliverPortDisconnect(portId) }
        }
    }

    fun closeAllForExtension(extId: String) {
        val toRemove = ports.values.filter { it.extId == extId }
        for (rec in toRemove) {
            ports.remove(rec.portId)
            mainHandler.post {
                runCatching { rec.client.deliverPortDisconnect(rec.portId) }
            }
        }
    }
}
