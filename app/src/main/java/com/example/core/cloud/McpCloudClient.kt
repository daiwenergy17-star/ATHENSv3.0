package com.example.core.cloud

import android.content.Context
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

class McpCloudClient(
    private val mcpUrl: String,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient()
) {
    constructor(
        context: Context,
        okHttpClient: OkHttpClient = defaultOkHttpClient()
    ) : this(
        mcpUrl = context.getString(R.string.athens_cloud_mcp_url),
        okHttpClient = okHttpClient
    )

    suspend fun listSubAgents(limit: Int = 20): Result<List<JSONObject>> = withContext(Dispatchers.IO) {
        val params = JSONObject().put("limit", limit.coerceIn(1, 100))
        callJsonRpc(METHOD_SUB_AGENT_LIST, params).map { resultObj ->
            val items: JSONArray? = resultObj.optJSONArray("items")
            if (items == null) {
                emptyList()
            } else {
                buildList {
                    for (i in 0 until items.length()) {
                        items.optJSONObject(i)?.let { add(it) }
                    }
                }
            }
        }
    }

    suspend fun getSubAgentStatus(agentId: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        val params = JSONObject().put("agent_id", agentId)
        callJsonRpc(METHOD_SUB_AGENT_STATUS, params)
    }

    suspend fun sendSubAgentCommand(
        agentId: String,
        command: String,
        payload: JSONObject = JSONObject()
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val params = JSONObject().apply {
            put("agent_id", agentId)
            put("command", command)
            put("payload", payload)
        }
        callJsonRpc(METHOD_SUB_AGENT_COMMAND, params)
    }

    suspend fun callTool(
        toolName: String,
        arguments: JSONObject = JSONObject()
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val params = JSONObject().apply {
            put("name", toolName)
            put("arguments", arguments)
        }
        callJsonRpc(METHOD_TOOLS_CALL, params)
    }

    private fun callJsonRpc(method: String, params: JSONObject): Result<JSONObject> {
        return runCatching {
            val rpcPayload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", UUID.randomUUID().toString())
                put("method", method)
                put("params", params)
            }
            val request = Request.Builder()
                .url(mcpUrl)
                .post(rpcPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("MCP Cloud HTTP ${response.code}: ${rawBody.take(300)}")
                }
                val json = if (rawBody.isBlank()) JSONObject() else JSONObject(rawBody)
                val rpcError = json.optJSONObject("error")
                if (rpcError != null) {
                    val code = rpcError.optInt("code", -32000)
                    val message = rpcError.optString("message", "Unknown JSON-RPC error")
                    throw IOException("MCP JSON-RPC error ($code): $message")
                }
                val result = json.optJSONObject("result") ?: JSONObject()
                val contentArray = result.optJSONArray("content")
                if (contentArray != null && contentArray.length() > 0) {
                    val text = contentArray.optJSONObject(0)?.optString("text").orEmpty()
                    if (text.startsWith("{")) {
                        return@use JSONObject(text)
                    }
                }
                result
            }
        }
    }

    companion object {
        const val METHOD_SUB_AGENT_LIST = "athens.sub_agent.list"
        const val METHOD_SUB_AGENT_STATUS = "athens.sub_agent.status"
        const val METHOD_SUB_AGENT_COMMAND = "athens.sub_agent.command"
        const val METHOD_TOOLS_CALL = "tools/call"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
