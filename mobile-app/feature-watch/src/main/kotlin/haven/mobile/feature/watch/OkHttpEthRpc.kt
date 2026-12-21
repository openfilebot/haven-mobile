package haven.mobile.feature.watch

import studio.zaha.uniswap.eth.BlockTag
import studio.zaha.uniswap.eth.EthRpc
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.eth.MiniJson
import studio.zaha.uniswap.eth.RpcException
import studio.zaha.uniswap.eth.RpcRevertedException
import studio.zaha.uniswap.eth.multicallOrThrow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.util.concurrent.TimeUnit

/**
 * [EthRpc] over OkHttp for Android (the SDK's built-in client uses
 * `java.net.http`, which doesn't exist on Android).
 *
 * `eth_call` carries an explicit generous gas cap: quoter simulation (the
 * callback swap) is routinely starved by RPC default caps and reverts empty
 * without it — same lesson the old hand-rolled v3 trade code learned.
 */
class OkHttpEthRpc(
    private val url: String,
    private val http: OkHttpClient = sharedClient,
    /** Fallback endpoints tried in order when [url] fails. */
    private val fallbackUrls: List<String> = emptyList(),
) : EthRpc {
    private var requestId = 0L
    private val endpointCursor = java.util.concurrent.atomic.AtomicInteger(0)

    /** All endpoints in the order this call should try them (rotating start). */
    internal fun endpointsInOrder(): List<String> {
        val all = (listOf(url) + fallbackUrls).distinct()
        if (all.size == 1) return all
        val start = Math.floorMod(endpointCursor.getAndIncrement(), all.size)
        return all.drop(start) + all.take(start)
    }

    override fun ethCall(to: String, data: String, blockTag: BlockTag): String {
        val params = JSONArray()
            .put(JSONObject().put("to", to).put("data", data).put("gas", "0x2faf080"))
            .put(blockTagParam(blockTag))
        val result = rpc("eth_call", params)
        return result as? String
            ?: throw RpcException("eth_call returned non-string result: $result")
    }

    override fun getBalance(address: String, blockTag: BlockTag): BigInteger {
        val result = rpc("eth_getBalance", JSONArray().put(address).put(blockTagParam(blockTag)))
        return Hex.parseQuantity(result as String)
    }

    override fun getBlockTimestamp(blockTag: BlockTag): BigInteger {
        val result = rpc(
            "eth_getBlockByNumber",
            JSONArray().put(blockTagParam(blockTag)).put(false),
        )
        val block = result as? Map<*, *>
            ?: throw RpcException("eth_getBlockByNumber returned: $result")
        val timestamp = block["timestamp"] as? String
            ?: throw RpcException("Block response missing timestamp: $result")
        return Hex.parseQuantity(timestamp)
    }

    override fun chainId(): Long {
        val result = rpc("eth_chainId", JSONArray())
        return Hex.parseQuantity(result as String).toLong()
    }

    override fun multicall(calls: List<EthRpc.RpcCall>, blockTag: BlockTag): List<String> =
        multicallOrThrow(calls, blockTag)

    /** Raw single-method call used by the wallet receipt poller. Returns null on mismatch. */
    fun rawCall(method: String, params: JSONArray): Any? = try {
        rpc(method, params)
    } catch (_: Exception) {
        null
    }

    private fun blockTagParam(tag: BlockTag): Any = when (tag) {
        BlockTag.Latest -> "latest"
        BlockTag.Pending -> "pending"
        BlockTag.Safe -> "safe"
        BlockTag.Finalized -> "finalized"
        is BlockTag.Number -> Hex.quantity(tag.blockNumber)
    }

    private fun rpc(method: String, params: JSONArray): Any? {
        var lastFailure: Exception? = null
        for (endpoint in endpointsInOrder()) {
            try {
                return rpcOnce(endpoint, method, params)
            } catch (e: RpcRevertedException) {
                // A revert is the chain's answer, not an endpoint failure:
                // rotating would only ask another node the same question.
                throw e
            } catch (e: Exception) {
                lastFailure = e
            }
        }
        throw lastFailure ?: RpcException("JSON-RPC $method failed on every endpoint")
    }

    private fun rpcOnce(endpoint: String, method: String, params: JSONArray): Any? {
        val id = synchronized(this) { ++requestId }
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .put("params", params)
            .toString()
            .toRequestBody(jsonMedia)
        val request = Request.Builder().url(endpoint).post(body).build()
        val text = http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RpcException("JSON-RPC $method HTTP ${resp.code}: ${resp.message}")
            }
            resp.body?.string()
                ?: throw RpcException("JSON-RPC $method returned empty body")
        }
        val parsed = MiniJson.parse(text) as? Map<*, *>
            ?: throw RpcException("JSON-RPC $method returned non-object: $text")
        val error = parsed["error"] as? Map<*, *>
        if (error != null) {
            val message = error["message"]?.toString() ?: "RPC error"
            throw RpcRevertedException("JSON-RPC $method reverted: $message", error["data"]?.toString())
        }
        return parsed["result"]
    }

    companion object {
        private val jsonMedia = "application/json".toMediaType()

        val sharedClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            // Overall deadline per attempt: connect+read alone let a slow
            // endpoint hold a balance check for minutes across fallbacks.
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
