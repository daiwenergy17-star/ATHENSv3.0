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

class FirestoreSyncManager(
    private val mcpUrl: String,
    private val projectId: String,
    private val databaseId: String,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient()
) {
    constructor(
        context: Context,
        okHttpClient: OkHttpClient = defaultOkHttpClient()
    ) : this(
        mcpUrl = context.getString(R.string.athens_cloud_mcp_url),
        projectId = context.getString(R.string.athens_firebase_project_id),
        databaseId = context.getString(R.string.athens_firestore_db_id),
        okHttpClient = okHttpClient
    )

    suspend fun writeDocument(
        collection: String,
        documentId: String,
        data: JSONObject
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val params = JSONObject().apply {
            put("project_id", projectId)
            put("database_id", databaseId)
            put("collection", collection)
            put("document_id", documentId)
            put("data", data)
        }
        callJsonRpc(METHOD_FIRESTORE_WRITE, params)
    }

    suspend fun readDocument(
        collection: String,
        documentId: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val params = JSONObject().apply {
            put("project_id", projectId)
            put("database_id", databaseId)
            put("collection", collection)
            put("document_id", documentId)
        }
        callJsonRpc(METHOD_FIRESTORE_READ, params)
    }

    suspend fun listDocuments(
        collection: String,
        limit: Int = 20
    ): Result<List<JSONObject>> = withContext(Dispatchers.IO) {
        val params = JSONObject().apply {
            put("project_id", projectId)
            put("database_id", databaseId)
            put("collection", collection)
            put("limit", limit.coerceIn(1, 100))
        }
        callJsonRpc(METHOD_FIRESTORE_LIST, params).map { resultObj ->
            val itemsArray: JSONArray? = resultObj.optJSONArray("items")
                ?: resultObj.optJSONArray("documents")
            if (itemsArray == null) {
                emptyList()
            } else {
                buildList {
                    for (i in 0 until itemsArray.length()) {
                        itemsArray.optJSONObject(i)?.let { add(it) }
                    }
                }
            }
        }
    }

    suspend fun writeSubAgentMemory(documentId: String, data: JSONObject): Result<JSONObject> =
        writeDocument(COLLECTION_SUB_AGENT_MEMORY, documentId, data)

    suspend fun listSubAgentMemory(limit: Int = 20): Result<List<JSONObject>> =
        listDocuments(COLLECTION_SUB_AGENT_MEMORY, limit)

    suspend fun writeSubAgentState(agentId: String, data: JSONObject): Result<JSONObject> =
        writeDocument(COLLECTION_SUB_AGENT_STATE, agentId, data)

    suspend fun readSubAgentState(agentId: String): Result<JSONObject> =
        readDocument(COLLECTION_SUB_AGENT_STATE, agentId)

    suspend fun enqueueTask(taskId: String, data: JSONObject): Result<JSONObject> =
        writeDocument(COLLECTION_TASK_QUEUE, taskId, data)

    suspend fun listTasks(limit: Int = 20): Result<List<JSONObject>> =
        listDocuments(COLLECTION_TASK_QUEUE, limit)

    suspend fun writeAuditLog(logId: String, data: JSONObject): Result<JSONObject> =
        writeDocument(COLLECTION_AUDIT_LOG, logId, data)

    private fun callJsonRpc(method: String, params: JSONObject): Result<JSONObject> {
        return runCatching {
            val rpcPayload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", UUID.randomUUID().toString())
                put("method", method)
                put("params", params)
            }

            val requestBody = rpcPayload.toString().toRequestBody(JSON_MEDIA_TYPE)
            val request = Request.Builder()
                .url(mcpUrl)
                .post(requestBody)
                .header("Accept", "application/json")
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("MCP HTTP ${response.code}: ${rawBody.take(300)}")
                }
                val json = if (rawBody.isBlank()) JSONObject() else JSONObject(rawBody)
                val rpcError = json.optJSONObject("error")
                if (rpcError != null) {
                    val code = rpcError.optInt("code", -32000)
                    val message = rpcError.optString("message", "Unknown JSON-RPC error")
                    throw IOException("JSON-RPC error ($code): $message")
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
        const val COLLECTION_SUB_AGENT_MEMORY = "sub_agent_memory"
        const val COLLECTION_SUB_AGENT_STATE = "sub_agent_state"
        const val COLLECTION_TASK_QUEUE = "task_queue"
        const val COLLECTION_AUDIT_LOG = "audit_log"

        const val METHOD_FIRESTORE_WRITE = "athens.firestore.write"
        const val METHOD_FIRESTORE_READ = "athens.firestore.read"
        const val METHOD_FIRESTORE_LIST = "athens.firestore.list"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
