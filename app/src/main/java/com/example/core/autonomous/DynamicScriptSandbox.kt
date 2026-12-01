package com.example.core.autonomous

import android.os.SystemClock
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.bridge.TermuxSshBridge
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.protocol.ProtocolEngine
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.ToolExecutionEvent
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

class DynamicScriptSandbox(
    private val telemetryCollector: DeviceTelemetryCollector,
    private val auditLogDao: AuditLogDao,
    private val memoryManager: TotalRecallMemoryManager? = null,
    private val protocolEngine: ProtocolEngine? = null,
    private val httpWebhookBridge: HttpWebhookBridge? = null,
    private val termuxSshBridge: TermuxSshBridge? = null,
    private val toolExecutor: (suspend (toolName: String, args: JsonObject, offlineOnly: Boolean) -> ToolExecutionEvent)? = null
) {
    suspend fun execute(request: SandboxExecutionRequest): SandboxExecutionResult {
        val start = SystemClock.elapsedRealtime()
        val effectiveTimeout = request.timeoutMs.coerceIn(
            SandboxExecutionRequest.MIN_SANDBOX_TIMEOUT_MS,
            SandboxExecutionRequest.MAX_SANDBOX_TIMEOUT_MS
        )
        val trimmed = request.script.trim()

        val result = if (trimmed.isEmpty()) {
            SandboxExecutionResult(
                success = false,
                language = request.language,
                output = "",
                errorMessage = "สคริปต์หรือคำสั่ง Sandbox ว่างเปล่าครับนายท่าน",
                durationMs = 1L
            )
        } else if (trimmed.length > MAX_SCRIPT_LENGTH) {
            SandboxExecutionResult(
                success = false,
                language = request.language,
                output = "",
                errorMessage = "ความยาวสคริปต์เกินขีดจำกัดปลอดภัย ($MAX_SCRIPT_LENGTH ตัวอักษร) ครับนายท่าน",
                durationMs = 1L
            )
        } else {
            try {
                withTimeout(effectiveTimeout) {
                    when (request.language) {
                        SandboxLanguage.ATHENS_SCRIPT -> withContext(Dispatchers.Default) {
                            runAthensScript(trimmed, request.inputs)
                        }
                        SandboxLanguage.COMMAND_PIPELINE -> runCommandPipeline(trimmed, request.offlineOnly)
                        SandboxLanguage.TERMUX_SSH -> runTermuxSsh(trimmed, effectiveTimeout, request.offlineOnly)
                    }
                }
            } catch (timeout: TimeoutCancellationException) {
                val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                SandboxExecutionResult(
                    success = false,
                    language = request.language,
                    output = "",
                    timedOut = true,
                    errorMessage = "Sandbox ทำงานเกินเวลาที่กำหนด (${effectiveTimeout}ms) จึงตัดการทำงานอัตโนมัติครับนายท่าน (${timeout.message ?: "Timeout"})",
                    durationMs = dur
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                SandboxExecutionResult(
                    success = false,
                    language = request.language,
                    output = "",
                    errorMessage = t.localizedMessage ?: "Sandbox execution error",
                    durationMs = dur
                )
            }
        }

        val finalDuration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        val normalized = result.copy(durationMs = finalDuration)
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "SANDBOX",
                    actionName = buildString {
                        append("sandbox_")
                        append(request.language.name.lowercase(Locale.US))
                        if (normalized.timedOut) append(" [TIMEOUT]")
                        if (request.offlineOnly) append(" [Offline]")
                    },
                    inputPayload = trimmed.take(400),
                    outputPayload = if (normalized.success) {
                        normalized.output.ifBlank { normalized.logs.joinToString("\n") }.take(1000)
                    } else {
                        normalized.errorMessage.take(1000)
                    },
                    success = normalized.success,
                    durationMs = finalDuration
                )
            )
        }
        return normalized
    }

    private suspend fun runAthensScript(
        source: String,
        inputs: Map<String, String>
    ): SandboxExecutionResult {
        val telemetry = telemetryCollector.capture()
        val env = LinkedHashMap<String, Any?>().apply {
            put("battery", telemetry.batteryPercent.toDouble())
            put("is_charging", telemetry.isCharging)
            put("ram_free_mb", telemetry.availableRamMb.toDouble())
            put("ram_total_mb", telemetry.totalRamMb.toDouble())
            put("ram_used_pct", telemetry.ramUsagePercent.toDouble())
            put("storage_free_gb", telemetry.freeStorageGb)
            put("is_online", telemetry.isOnline)
            put("network", telemetry.networkStatus)
            put("device_model", telemetry.deviceModel)
            put("now_epoch_ms", System.currentTimeMillis().toDouble())
            inputs.forEach { (k, v) ->
                val cleanKey = k.trim()
                if (cleanKey.isNotEmpty()) {
                    put(cleanKey, parseInputScalar(v))
                }
            }
        }

        val logs = mutableListOf<String>()
        val interpreter = AthensScriptInterpreter(env, logs)
        val outcome = runCatching { interpreter.execute(source) }
        return outcome.fold(
            onSuccess = { returned ->
                val rendered = when {
                    returned != null && returned != Unit -> formatScriptValue(returned)
                    logs.isNotEmpty() -> logs.joinToString("\n")
                    else -> "OK"
                }
                SandboxExecutionResult(
                    success = true,
                    language = SandboxLanguage.ATHENS_SCRIPT,
                    output = rendered,
                    logs = logs.toList()
                )
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                SandboxExecutionResult(
                    success = false,
                    language = SandboxLanguage.ATHENS_SCRIPT,
                    output = logs.joinToString("\n"),
                    logs = logs.toList(),
                    errorMessage = err.localizedMessage ?: "ATHENS Script evaluation error"
                )
            }
        )
    }

    private suspend fun runCommandPipeline(
        source: String,
        offlineOnly: Boolean
    ): SandboxExecutionResult {
        val lines = source.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .take(MAX_PIPELINE_COMMANDS)

        if (lines.isEmpty()) {
            return SandboxExecutionResult(
                success = false,
                language = SandboxLanguage.COMMAND_PIPELINE,
                output = "",
                errorMessage = "ไม่พบคำสั่งที่รันได้ใน Command DSL ครับนายท่าน"
            )
        }

        val logs = mutableListOf<String>()
        var allSucceeded = true
        var lastError = ""

        for (line in lines) {
            coroutineContext.ensureActive()
            val parts = line.split(Regex("\\s+"), limit = 2)
            val cmd = parts[0].lowercase(Locale.US)
            val arg = parts.getOrElse(1) { "" }.trim()

            val stepOutcome = runCatching {
                when (cmd) {
                    "telemetry" -> {
                        val t = telemetryCollector.capture()
                        true to "Battery ${t.batteryPercent}%, RAM free ${t.availableRamMb} MB, Net ${t.networkStatus}"
                    }
                    "datetime" -> {
                        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
                            timeZone = TimeZone.getDefault()
                        }
                        true to fmt.format(Date())
                    }
                    "math" -> {
                        val eval = evaluateMathOrUnitExpression(arg)
                        true to formatScriptValue(eval)
                    }
                    "pause", "sleep" -> {
                        val ms = (arg.toLongOrNull() ?: 100L).coerceIn(0L, 60_000L)
                        delay(ms)
                        true to "Paused ${ms}ms"
                    }
                    "memory.search" -> {
                        val mgr = memoryManager ?: error("TotalRecallMemoryManager unavailable")
                        val hits = mgr.searchMemories(arg, 5)
                        true to if (hits.isEmpty()) "No memory matches for '$arg'" else hits.joinToString("; ") { "${it.title}: ${it.content.take(80)}" }
                    }
                    "memory.save" -> {
                        val mgr = memoryManager ?: error("TotalRecallMemoryManager unavailable")
                        val split = arg.split("|", limit = 2)
                        val title = split.getOrElse(0) { "Sandbox Note" }.trim().ifBlank { "Sandbox Note" }
                        val content = split.getOrElse(1) { arg }.trim()
                        mgr.saveManualOrSystemMemory(title = title, content = content, sourceType = "SANDBOX", tags = "sandbox")
                        true to "Saved memory '$title'"
                    }
                    "audit.search" -> {
                        val entries = if (arg.isBlank()) auditLogDao.getLatestLogs(5) else auditLogDao.searchLogs(arg, 5)
                        true to "Found ${entries.size} audit entries"
                    }
                    "protocol.run" -> {
                        val engine = protocolEngine ?: error("ProtocolEngine unavailable")
                        val res = if (offlineOnly) {
                            engine.executeOfflineProtocolByNameOrId(arg)
                        } else {
                            engine.executeProtocolByNameOrId(arg)
                        }
                        res.fold(
                            onSuccess = { it.success to it.spokenSummary },
                            onFailure = { false to (it.localizedMessage ?: "Protocol failed") }
                        )
                    }
                    "webhook" -> {
                        if (offlineOnly) {
                            false to "Network webhook command blocked in Offline mode"
                        } else {
                            val bridge = httpWebhookBridge ?: error("HttpWebhookBridge unavailable")
                            val wParts = arg.split(Regex("\\s+"), limit = 3)
                            val method = wParts.getOrNull(0)?.uppercase(Locale.US).orEmpty()
                            val url = wParts.getOrNull(1).orEmpty()
                            val body = wParts.getOrNull(2).orEmpty()
                            val res = bridge.executeRequest(url = url, method = method.ifBlank { "GET" }, bodyJson = body)
                            res.success to if (res.success) "HTTP ${res.statusCode}: ${res.responseBody.take(180)}" else res.errorMessage
                        }
                    }
                    "ssh" -> {
                        if (offlineOnly) {
                            false to "SSH command blocked in Offline mode"
                        } else {
                            val bridge = termuxSshBridge ?: error("TermuxSshBridge unavailable")
                            val res = bridge.executeCommand(command = arg)
                            res.success to if (res.success) res.stdout.take(240).ifBlank { "exit=0" } else res.errorMessage
                        }
                    }
                    "tool" -> {
                        val executor = toolExecutor ?: error("Tool executor unavailable")
                        val tParts = arg.split(Regex("\\s+"), limit = 2)
                        val toolName = tParts.getOrNull(0).orEmpty()
                        val rawArgs = tParts.getOrNull(1).orEmpty().ifBlank { "{}" }
                        val parsedObj = runCatching { Json.parseToJsonElement(rawArgs) as? JsonObject }.getOrNull() ?: buildJsonObject {}
                        val event = executor(toolName, parsedObj, offlineOnly)
                        event.success to event.resultJson.take(240)
                    }
                    else -> false to "Unknown Sandbox command: $cmd"
                }
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                false to (err.localizedMessage ?: "Command failed")
            }

            if (!stepOutcome.first) {
                allSucceeded = false
                lastError = stepOutcome.second
            }
            logs += "[$cmd] ${if (stepOutcome.first) "OK" else "ERR"}: ${stepOutcome.second}"
        }

        return SandboxExecutionResult(
            success = allSucceeded,
            language = SandboxLanguage.COMMAND_PIPELINE,
            output = logs.joinToString("\n"),
            logs = logs,
            errorMessage = if (allSucceeded) "" else lastError
        )
    }

    private suspend fun runTermuxSsh(
        command: String,
        timeoutMs: Long,
        offlineOnly: Boolean
    ): SandboxExecutionResult {
        if (offlineOnly) {
            return SandboxExecutionResult(
                success = false,
                language = SandboxLanguage.TERMUX_SSH,
                output = "",
                errorMessage = "Termux/SSH sandbox is unavailable in Offline mode."
            )
        }
        val bridge = termuxSshBridge ?: return SandboxExecutionResult(
            success = false,
            language = SandboxLanguage.TERMUX_SSH,
            output = "",
            errorMessage = "TermuxSshBridge is not initialized."
        )
        val res = bridge.executeCommand(command = command, timeoutMs = timeoutMs)
        return SandboxExecutionResult(
            success = res.success,
            language = SandboxLanguage.TERMUX_SSH,
            output = res.stdout.ifBlank { if (res.success) "exit=${res.exitStatus}" else res.stderr },
            logs = listOfNotNull(
                res.stdout.takeIf { it.isNotBlank() },
                res.stderr.takeIf { it.isNotBlank() }?.let { "stderr: $it" }
            ),
            errorMessage = if (res.success) "" else res.errorMessage
        )
    }

    private fun parseInputScalar(raw: String): Any? {
        val trimmed = raw.trim()
        return when {
            trimmed.equals("true", ignoreCase = true) -> true
            trimmed.equals("false", ignoreCase = true) -> false
            trimmed.toDoubleOrNull() != null -> trimmed.toDouble()
            else -> trimmed
        }
    }

    companion object {
        const val MAX_SCRIPT_LENGTH = 8_192
        const val MAX_STATEMENTS = 2_000
        const val MAX_LOOP_ITERATIONS = 500
        const val MAX_PIPELINE_COMMANDS = 20

        internal fun evaluateMathOrUnitExpression(raw: String): Any {
            val expr = raw.trim()
            require(expr.isNotEmpty()) { "Empty math expression" }
            val unitRegex = Regex("""^\s*([-+]?\d+(?:\.\d+)?)\s*([a-zA-Z]+)\s+(?:to|in)\s+([a-zA-Z]+)\s*$""", RegexOption.IGNORE_CASE)
            val match = unitRegex.matchEntire(expr)
            if (match != null) {
                val value = match.groupValues[1].toDouble()
                val from = match.groupValues[2].lowercase(Locale.US)
                val to = match.groupValues[3].lowercase(Locale.US)
                val converted = when (from to to) {
                    "c" to "f", "celsius" to "fahrenheit" -> (value * 9.0 / 5.0) + 32.0
                    "f" to "c", "fahrenheit" to "celsius" -> (value - 32.0) * 5.0 / 9.0
                    "km" to "mi" -> value * 0.621371
                    "mi" to "km" -> value / 0.621371
                    "kg" to "lb" -> value * 2.20462
                    "lb" to "kg" -> value / 2.20462
                    "gb" to "mb" -> value * 1024.0
                    "mb" to "gb" -> value / 1024.0
                    "tb" to "gb" -> value * 1024.0
                    "gb" to "tb" -> value / 1024.0
                    else -> throw IllegalArgumentException("Unsupported conversion: $from -> $to")
                }
                return "${round(converted * 10000.0) / 10000.0} $to"
            }
            val env = mutableMapOf<String, Any?>()
            val parser = AthensScriptInterpreter(env, mutableListOf())
            return parser.evalSingleExpression(expr) ?: 0.0
        }

        internal fun formatScriptValue(value: Any?): String = when (value) {
            null -> "null"
            is Double -> if (value % 1.0 == 0.0 && abs(value) < 1e15) value.toLong().toString() else value.toString()
            is List<*> -> value.joinToString(prefix = "[", postfix = "]") { formatScriptValue(it) }
            else -> value.toString()
        }
    }
}

private class ReturnSignal(val value: Any?) : Throwable(null, null, false, false)

internal class AthensScriptInterpreter(
    private val env: MutableMap<String, Any?>,
    private val logs: MutableList<String>
) {
    private var statementsExecuted = 0

    suspend fun execute(source: String): Any? {
        val tokens = tokenize(source)
        val parser = ScriptParser(tokens)
        val statements = parser.parseProgram()
        return try {
            var lastValue: Any? = Unit
            for (stmt in statements) {
                lastValue = execStatement(stmt)
            }
            lastValue
        } catch (ret: ReturnSignal) {
            ret.value
        }
    }

    fun evalSingleExpression(exprSource: String): Any? {
        val tokens = tokenize(exprSource)
        val parser = ScriptParser(tokens)
        val expr = parser.parseStandaloneExpression()
        return evalExprSync(expr)
    }

    private suspend fun execStatement(stmt: Stmt): Any? {
        coroutineContext.ensureActive()
        if (++statementsExecuted > DynamicScriptSandbox.MAX_STATEMENTS) {
            throw IllegalStateException("Sandbox statement budget exceeded (${DynamicScriptSandbox.MAX_STATEMENTS})")
        }
        if (statementsExecuted % 16 == 0) yield()

        return when (stmt) {
            is Stmt.Assign -> {
                val value = evalExpr(stmt.expr)
                env[stmt.name] = value
                value
            }
            is Stmt.Return -> throw ReturnSignal(stmt.expr?.let { evalExpr(it) })
            is Stmt.Emit -> {
                val value = evalExpr(stmt.expr)
                val formatted = DynamicScriptSandbox.formatScriptValue(value)
                logs += formatted
                formatted
            }
            is Stmt.If -> {
                val cond = toBool(evalExpr(stmt.cond))
                val branch = if (cond) stmt.thenBody else stmt.elseBody
                var last: Any? = Unit
                for (inner in branch) last = execStatement(inner)
                last
            }
            is Stmt.Repeat -> {
                val count = toDouble(evalExpr(stmt.countExpr)).toInt()
                require(count >= 0) { "repeat count must be >= 0" }
                require(count <= DynamicScriptSandbox.MAX_LOOP_ITERATIONS) {
                    "Loop guard triggered: repeat($count) exceeds limit ${DynamicScriptSandbox.MAX_LOOP_ITERATIONS}"
                }
                var last: Any? = Unit
                repeat(count) {
                    coroutineContext.ensureActive()
                    for (inner in stmt.body) last = execStatement(inner)
                }
                last
            }
            is Stmt.While -> {
                var iterations = 0
                var last: Any? = Unit
                while (toBool(evalExpr(stmt.cond))) {
                    coroutineContext.ensureActive()
                    if (++iterations > DynamicScriptSandbox.MAX_LOOP_ITERATIONS) {
                        throw IllegalStateException("Loop guard triggered: while loop exceeded ${DynamicScriptSandbox.MAX_LOOP_ITERATIONS} iterations")
                    }
                    for (inner in stmt.body) last = execStatement(inner)
                    yield()
                }
                last
            }
            is Stmt.ExprStmt -> evalExpr(stmt.expr)
        }
    }

    private suspend fun evalExpr(expr: Expr): Any? {
        coroutineContext.ensureActive()
        if (expr is Expr.Call && expr.name.lowercase(Locale.US) in setOf("pause", "sleep")) {
            val rawMs = expr.args.firstOrNull()?.let { evalExpr(it) }
            val ms = toDouble(rawMs).toLong().coerceIn(0L, 60_000L)
            delay(ms)
            return ms.toDouble()
        }
        return when (expr) {
            is Expr.Literal -> expr.value
            is Expr.TemplateString -> interpolate(expr.raw)
            is Expr.Var -> if (env.containsKey(expr.name)) env[expr.name] else throw IllegalArgumentException("Undefined variable '${expr.name}'")
            is Expr.ListLit -> expr.elements.map { evalExpr(it) }
            is Expr.Unary -> evalUnary(expr.op, evalExpr(expr.inner))
            is Expr.Binary -> evalBinary(expr.op, expr.left, expr.right)
            is Expr.Call -> evalBuiltinCall(expr.name, expr.args.map { evalExpr(it) })
        }
    }

    private fun evalExprSync(expr: Expr): Any? = when (expr) {
        is Expr.Literal -> expr.value
        is Expr.TemplateString -> expr.raw
        is Expr.Var -> env[expr.name] ?: throw IllegalArgumentException("Undefined variable '${expr.name}'")
        is Expr.ListLit -> expr.elements.map { evalExprSync(it) }
        is Expr.Unary -> evalUnary(expr.op, evalExprSync(expr.inner))
        is Expr.Binary -> evalBinarySync(expr.op, expr.left, expr.right)
        is Expr.Call -> evalBuiltinCall(expr.name, expr.args.map { evalExprSync(it) })
    }

    private fun interpolate(template: String): String {
        val regex = Regex("""\$\{([a-zA-Z_][a-zA-Z0-9_]*)\}""")
        return regex.replace(template) { match ->
            val key = match.groupValues[1]
            if (env.containsKey(key)) DynamicScriptSandbox.formatScriptValue(env[key]) else match.value
        }
    }

    private fun evalUnary(op: String, v: Any?): Any? = when (op) {
        "-" -> -toDouble(v)
        "+" -> toDouble(v)
        "!" -> !toBool(v)
        else -> throw IllegalArgumentException("Unsupported unary operator '$op'")
    }

    private suspend fun evalBinary(op: String, leftExpr: Expr, rightExpr: Expr): Any? {
        if (op == "&&") return toBool(evalExpr(leftExpr)) && toBool(evalExpr(rightExpr))
        if (op == "||") return toBool(evalExpr(leftExpr)) || toBool(evalExpr(rightExpr))
        return applyBinaryOp(op, evalExpr(leftExpr), evalExpr(rightExpr))
    }

    private fun evalBinarySync(op: String, leftExpr: Expr, rightExpr: Expr): Any? {
        if (op == "&&") return toBool(evalExprSync(leftExpr)) && toBool(evalExprSync(rightExpr))
        if (op == "||") return toBool(evalExprSync(leftExpr)) || toBool(evalExprSync(rightExpr))
        return applyBinaryOp(op, evalExprSync(leftExpr), evalExprSync(rightExpr))
    }

    private fun applyBinaryOp(op: String, l: Any?, r: Any?): Any {
        return when (op) {
            "+" -> if (l is String || r is String) {
                DynamicScriptSandbox.formatScriptValue(l) + DynamicScriptSandbox.formatScriptValue(r)
            } else if (l is List<*> && r is List<*>) {
                l + r
            } else {
                toDouble(l) + toDouble(r)
            }
            "-" -> toDouble(l) - toDouble(r)
            "*" -> toDouble(l) * toDouble(r)
            "/" -> {
                val denom = toDouble(r)
                require(denom != 0.0) { "Division by zero" }
                toDouble(l) / denom
            }
            "%" -> {
                val denom = toDouble(r)
                require(denom != 0.0) { "Modulo by zero" }
                toDouble(l) % denom
            }
            "^" -> toDouble(l).pow(toDouble(r))
            "==" -> valuesEqual(l, r)
            "!=" -> !valuesEqual(l, r)
            "<" -> toDouble(l) < toDouble(r)
            "<=" -> toDouble(l) <= toDouble(r)
            ">" -> toDouble(l) > toDouble(r)
            ">=" -> toDouble(l) >= toDouble(r)
            else -> throw IllegalArgumentException("Unsupported operator '$op'")
        }
    }

    private fun valuesEqual(l: Any?, r: Any?): Boolean {
        if (l is Number && r is Number) return l.toDouble() == r.toDouble()
        return l == r
    }

    private fun evalBuiltinCall(rawName: String, args: List<Any?>): Any? {
        val name = rawName.lowercase(Locale.US)
        return when (name) {
            "sqrt" -> sqrt(toDouble(args.firstOrNull()))
            "abs" -> abs(toDouble(args.firstOrNull()))
            "round" -> round(toDouble(args.firstOrNull()))
            "floor" -> floor(toDouble(args.firstOrNull()))
            "ceil" -> ceil(toDouble(args.firstOrNull()))
            "pow" -> toDouble(args.getOrNull(0)).pow(toDouble(args.getOrNull(1)))
            "min" -> minOf(toDouble(args.getOrNull(0)), toDouble(args.getOrNull(1)))
            "max" -> maxOf(toDouble(args.getOrNull(0)), toDouble(args.getOrNull(1)))
            "len" -> when (val target = args.firstOrNull()) {
                is String -> target.length.toDouble()
                is List<*> -> target.size.toDouble()
                else -> 0.0
            }
            "upper" -> DynamicScriptSandbox.formatScriptValue(args.firstOrNull()).uppercase(Locale.US)
            "lower" -> DynamicScriptSandbox.formatScriptValue(args.firstOrNull()).lowercase(Locale.US)
            "trim" -> DynamicScriptSandbox.formatScriptValue(args.firstOrNull()).trim()
            "contains" -> DynamicScriptSandbox.formatScriptValue(args.getOrNull(0))
                .contains(DynamicScriptSandbox.formatScriptValue(args.getOrNull(1)), ignoreCase = true)
            "replace" -> DynamicScriptSandbox.formatScriptValue(args.getOrNull(0)).replace(
                DynamicScriptSandbox.formatScriptValue(args.getOrNull(1)),
                DynamicScriptSandbox.formatScriptValue(args.getOrNull(2))
            )
            "split" -> {
                val text = DynamicScriptSandbox.formatScriptValue(args.getOrNull(0))
                val sep = DynamicScriptSandbox.formatScriptValue(args.getOrNull(1) ?: ",")
                text.split(sep)
            }
            "join" -> {
                val list = args.getOrNull(0) as? List<*> ?: emptyList<Any?>()
                val sep = DynamicScriptSandbox.formatScriptValue(args.getOrNull(1) ?: ", ")
                list.joinToString(sep) { DynamicScriptSandbox.formatScriptValue(it) }
            }
            "sum" -> {
                val list = args.getOrNull(0) as? List<*> ?: args
                list.sumOf { toDouble(it) }
            }
            "avg" -> {
                val list = args.getOrNull(0) as? List<*> ?: args
                if (list.isEmpty()) 0.0 else list.sumOf { toDouble(it) } / list.size.toDouble()
            }
            "get" -> {
                val target = args.getOrNull(0)
                val idx = toDouble(args.getOrNull(1)).toInt()
                when (target) {
                    is List<*> -> target.getOrNull(idx)
                    is String -> target.getOrNull(idx)?.toString()
                    else -> null
                }
            }
            "str" -> DynamicScriptSandbox.formatScriptValue(args.firstOrNull())
            "num" -> toDouble(args.firstOrNull())
            "bool" -> toBool(args.firstOrNull())
            "convert" -> DynamicScriptSandbox.evaluateMathOrUnitExpression(
                DynamicScriptSandbox.formatScriptValue(args.firstOrNull())
            )
            "json_get" -> extractJsonPath(
                DynamicScriptSandbox.formatScriptValue(args.getOrNull(0)),
                DynamicScriptSandbox.formatScriptValue(args.getOrNull(1))
            )
            "emit", "print" -> {
                val text = args.joinToString(" ") { DynamicScriptSandbox.formatScriptValue(it) }
                logs += text
                text
            }
            else -> throw IllegalArgumentException("Unknown sandbox function '$rawName'")
        }
    }

    private fun extractJsonPath(rawJson: String, path: String): Any? {
        var current: JsonElement = runCatching { Json.parseToJsonElement(rawJson) }.getOrNull() ?: return null
        val keys = path.split('.').filter { it.isNotBlank() }
        for (key in keys) {
            current = when (current) {
                is JsonObject -> current[key] ?: return null
                is JsonArray -> key.toIntOrNull()?.let { current.getOrNull(it) } ?: return null
                else -> return null
            }
        }
        return when (current) {
            is JsonPrimitive -> when {
                current.isString -> current.content
                current.content.equals("true", ignoreCase = true) -> true
                current.content.equals("false", ignoreCase = true) -> false
                current.content.toDoubleOrNull() != null -> current.content.toDouble()
                else -> current.content
            }
            else -> current.toString()
        }
    }

    private fun toDouble(value: Any?): Double = when (value) {
        is Number -> value.toDouble()
        is Boolean -> if (value) 1.0 else 0.0
        is String -> value.trim().toDoubleOrNull()
            ?: throw IllegalArgumentException("Cannot convert '$value' to number")
        else -> throw IllegalArgumentException("Expected numeric value but found ${value ?: "null"}")
    }

    private fun toBool(value: Any?): Boolean = when (value) {
        null -> false
        is Boolean -> value
        is Number -> value.toDouble() != 0.0
        is String -> value.isNotBlank() && !value.equals("false", ignoreCase = true)
        is List<*> -> value.isNotEmpty()
        else -> true
    }

    private sealed interface Tok {
        data class Num(val value: Double) : Tok
        data class Str(val value: String) : Tok
        data class Ident(val value: String) : Tok
        data class Op(val value: String) : Tok
        data class Sym(val value: Char) : Tok
        data object Newline : Tok
    }

    private fun tokenize(input: String): List<Tok> {
        val tokens = mutableListOf<Tok>()
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                c == '\n' -> {
                    tokens += Tok.Newline
                    i++
                }
                c.isWhitespace() -> i++
                c == '#' || (c == '/' && i + 1 < input.length && input[i + 1] == '/') -> {
                    while (i < input.length && input[i] != '\n') i++
                }
                c == '"' || c == '\'' -> {
                    val quote = c
                    i++
                    val sb = StringBuilder()
                    var closed = false
                    while (i < input.length) {
                        val ch = input[i]
                        if (ch == '\\' && i + 1 < input.length) {
                            val next = input[i + 1]
                            sb.append(
                                when (next) {
                                    'n' -> '\n'
                                    't' -> '\t'
                                    else -> next
                                }
                            )
                            i += 2
                        } else if (ch == quote) {
                            closed = true
                            i++
                            break
                        } else {
                            sb.append(ch)
                            i++
                        }
                    }
                    require(closed) { "Unterminated string literal" }
                    tokens += Tok.Str(sb.toString())
                }
                c.isDigit() || (c == '.' && i + 1 < input.length && input[i + 1].isDigit()) -> {
                    val start = i
                    while (i < input.length && (input[i].isDigit() || input[i] == '.')) i++
                    tokens += Tok.Num(input.substring(start, i).toDouble())
                }
                c.isLetter() || c == '_' -> {
                    val start = i
                    while (i < input.length && (input[i].isLetterOrDigit() || input[i] == '_')) i++
                    tokens += Tok.Ident(input.substring(start, i))
                }
                i + 1 < input.length && input.substring(i, i + 2) in setOf("==", "!=", "<=", ">=", "&&", "||") -> {
                    tokens += Tok.Op(input.substring(i, i + 2))
                    i += 2
                }
                c in setOf('+', '-', '*', '/', '%', '^', '=', '<', '>', '!') -> {
                    tokens += Tok.Op(c.toString())
                    i++
                }
                c in setOf('(', ')', '{', '}', '[', ']', ',', ';') -> {
                    tokens += Tok.Sym(c)
                    i++
                }
                else -> throw IllegalArgumentException("Unexpected character '$c' in sandbox script")
            }
        }
        return tokens
    }

    private sealed interface Stmt {
        data class Assign(val name: String, val expr: Expr) : Stmt
        data class Return(val expr: Expr?) : Stmt
        data class Emit(val expr: Expr) : Stmt
        data class If(val cond: Expr, val thenBody: List<Stmt>, val elseBody: List<Stmt>) : Stmt
        data class Repeat(val countExpr: Expr, val body: List<Stmt>) : Stmt
        data class While(val cond: Expr, val body: List<Stmt>) : Stmt
        data class ExprStmt(val expr: Expr) : Stmt
    }

    private sealed interface Expr {
        data class Literal(val value: Any?) : Expr
        data class TemplateString(val raw: String) : Expr
        data class Var(val name: String) : Expr
        data class ListLit(val elements: List<Expr>) : Expr
        data class Unary(val op: String, val inner: Expr) : Expr
        data class Binary(val op: String, val left: Expr, val right: Expr) : Expr
        data class Call(val name: String, val args: List<Expr>) : Expr
    }

    private class ScriptParser(private val tokens: List<Tok>) {
        private var pos = 0
        private var depth = 0

        fun parseProgram(): List<Stmt> {
            val out = mutableListOf<Stmt>()
            skipSeparators()
            while (pos < tokens.size) {
                out += parseStatement()
                skipSeparators()
            }
            return out
        }

        fun parseStandaloneExpression(): Expr {
            skipSeparators()
            val expr = parseOr()
            skipSeparators()
            require(pos >= tokens.size) { "Unexpected trailing token '${peek()}'" }
            return expr
        }

        private fun parseStatement(): Stmt {
            val current = peek()
            if (current is Tok.Ident) {
                when (current.value) {
                    "let", "var" -> {
                        pos++
                        val nameTok = next() as? Tok.Ident
                            ?: throw IllegalArgumentException("Expected variable name after '${current.value}'")
                        expectOp("=")
                        return Stmt.Assign(nameTok.value, parseOr())
                    }
                    "return" -> {
                        pos++
                        val nextTok = peek()
                        val expr = if (nextTok == null || nextTok is Tok.Newline || nextTok == Tok.Sym(';') || nextTok == Tok.Sym('}')) {
                            null
                        } else {
                            parseOr()
                        }
                        return Stmt.Return(expr)
                    }
                    "if" -> return parseIf()
                    "repeat" -> return parseRepeat()
                    "while" -> return parseWhile()
                }
                val after = tokens.getOrNull(pos + 1)
                if (after == Tok.Op("=")) {
                    pos += 2
                    return Stmt.Assign(current.value, parseOr())
                }
            }
            return Stmt.ExprStmt(parseOr())
        }

        private fun parseIf(): Stmt.If {
            pos++ // 'if'
            expectSym('(')
            val cond = parseOr()
            expectSym(')')
            val thenBody = parseBlock()
            skipNewlines()
            val elseBody = if (peek() == Tok.Ident("else")) {
                pos++
                skipNewlines()
                if (peek() == Tok.Ident("if")) listOf(parseIf()) else parseBlock()
            } else {
                emptyList()
            }
            return Stmt.If(cond, thenBody, elseBody)
        }

        private fun parseRepeat(): Stmt.Repeat {
            pos++ // 'repeat'
            expectSym('(')
            val count = parseOr()
            expectSym(')')
            return Stmt.Repeat(count, parseBlock())
        }

        private fun parseWhile(): Stmt.While {
            pos++ // 'while'
            expectSym('(')
            val cond = parseOr()
            expectSym(')')
            return Stmt.While(cond, parseBlock())
        }

        private fun parseBlock(): List<Stmt> {
            skipNewlines()
            expectSym('{')
            val out = mutableListOf<Stmt>()
            skipSeparators()
            while (pos < tokens.size && peek() != Tok.Sym('}')) {
                out += parseStatement()
                skipSeparators()
            }
            expectSym('}')
            return out
        }

        private fun parseOr(): Expr = parseWithGuard {
            var left = parseAnd()
            while (peek() == Tok.Op("||")) {
                pos++
                left = Expr.Binary("||", left, parseAnd())
            }
            left
        }

        private fun parseAnd(): Expr {
            var left = parseEquality()
            while (peek() == Tok.Op("&&")) {
                pos++
                left = Expr.Binary("&&", left, parseEquality())
            }
            return left
        }

        private fun parseEquality(): Expr {
            var left = parseComparison()
            while (true) {
                val op = (peek() as? Tok.Op)?.value
                if (op == "==" || op == "!=") {
                    pos++
                    left = Expr.Binary(op, left, parseComparison())
                } else break
            }
            return left
        }

        private fun parseComparison(): Expr {
            var left = parseAdditive()
            while (true) {
                val op = (peek() as? Tok.Op)?.value
                if (op in setOf("<", "<=", ">", ">=")) {
                    pos++
                    left = Expr.Binary(op!!, left, parseAdditive())
                } else break
            }
            return left
        }

        private fun parseAdditive(): Expr {
            var left = parseMultiplicative()
            while (true) {
                val op = (peek() as? Tok.Op)?.value
                if (op == "+" || op == "-") {
                    pos++
                    left = Expr.Binary(op, left, parseMultiplicative())
                } else break
            }
            return left
        }

        private fun parseMultiplicative(): Expr {
            var left = parsePower()
            while (true) {
                val op = (peek() as? Tok.Op)?.value
                if (op == "*" || op == "/" || op == "%") {
                    pos++
                    left = Expr.Binary(op, left, parsePower())
                } else break
            }
            return left
        }

        private fun parsePower(): Expr {
            val base = parseUnary()
            return if (peek() == Tok.Op("^")) {
                pos++
                Expr.Binary("^", base, parsePower())
            } else base
        }

        private fun parseUnary(): Expr {
            val op = (peek() as? Tok.Op)?.value
            if (op == "-" || op == "+" || op == "!") {
                pos++
                return Expr.Unary(op, parseUnary())
            }
            return parsePrimary()
        }

        private fun parsePrimary(): Expr {
            val tok = next() ?: throw IllegalArgumentException("Unexpected end of sandbox script")
            return when (tok) {
                is Tok.Num -> Expr.Literal(tok.value)
                is Tok.Str -> Expr.TemplateString(tok.value)
                is Tok.Ident -> when {
                    tok.value == "true" -> Expr.Literal(true)
                    tok.value == "false" -> Expr.Literal(false)
                    tok.value == "null" -> Expr.Literal(null)
                    peek() == Tok.Sym('(') -> {
                        pos++ // '('
                        val args = mutableListOf<Expr>()
                        if (peek() != Tok.Sym(')')) {
                            args += parseOr()
                            while (peek() == Tok.Sym(',')) {
                                pos++
                                args += parseOr()
                            }
                        }
                        expectSym(')')
                        Expr.Call(tok.value, args)
                    }
                    else -> Expr.Var(tok.value)
                }
                Tok.Sym('(') -> {
                    val inner = parseOr()
                    expectSym(')')
                    inner
                }
                Tok.Sym('[') -> {
                    val items = mutableListOf<Expr>()
                    if (peek() != Tok.Sym(']')) {
                        items += parseOr()
                        while (peek() == Tok.Sym(',')) {
                            pos++
                            items += parseOr()
                        }
                    }
                    expectSym(']')
                    Expr.ListLit(items)
                }
                else -> throw IllegalArgumentException("Unexpected token '$tok' in sandbox expression")
            }
        }

        private inline fun <T> parseWithGuard(block: () -> T): T {
            depth++
            require(depth <= 64) { "Sandbox expression nesting exceeds safe limit" }
            return try {
                block()
            } finally {
                depth--
            }
        }

        private fun peek(): Tok? = tokens.getOrNull(pos)
        private fun next(): Tok? = tokens.getOrNull(pos++)
        private fun skipNewlines() {
            while (peek() is Tok.Newline) pos++
        }
        private fun skipSeparators() {
            while (peek() is Tok.Newline || peek() == Tok.Sym(';')) pos++
        }
        private fun expectOp(expected: String) {
            val tok = next()
            require(tok == Tok.Op(expected)) { "Expected '$expected' but found '$tok'" }
        }
        private fun expectSym(expected: Char) {
            val tok = next()
            require(tok == Tok.Sym(expected)) { "Expected '$expected' but found '$tok'" }
        }
    }
}
