package app.kwallet.crypto

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

/**
 * Exact 1:1 port of Kwallet's EVM transaction signing (Legacy + EIP-1559),
 * EIP-191 personal_sign, EIP-712 eth_signTypedData_v4, and shared KwSend.check.
 */
object KwChainsEvm {
    data class EvmTx(
        val type: Int = 2, // 2 = EIP-1559, 0 = Legacy
        val chainId: Long = 1L,
        val nonce: Long = 0L,
        val maxPriorityFeePerGas: BigInteger = BigInteger.ZERO,
        val maxFeePerGas: BigInteger = BigInteger.ZERO,
        val gasPrice: BigInteger = BigInteger.ZERO,
        val gasLimit: BigInteger = BigInteger.valueOf(21000L),
        val to: String = "",
        val value: BigInteger = BigInteger.ZERO,
        val data: ByteArray = ByteArray(0)
    )

    data class SignedEvmTx(val rawHex: String, val txHash: String)

    fun signTransaction(privHex: String, tx: EvmTx): SignedEvmTx {
        val priv = KwBytes.unhex(privHex)
        val toBytes = if (tx.to.isBlank()) ByteArray(0) else KwBytes.unhex(tx.to)
        return if (tx.type == 2) {
            val unsigned = KwBytes.concat(
                byteArrayOf(0x02),
                KwBytes.rlpEncode(
                    listOf(
                        KwBytes.minimalBe(BigInteger.valueOf(tx.chainId)),
                        KwBytes.minimalBe(BigInteger.valueOf(tx.nonce)),
                        KwBytes.minimalBe(tx.maxPriorityFeePerGas),
                        KwBytes.minimalBe(tx.maxFeePerGas),
                        KwBytes.minimalBe(tx.gasLimit),
                        toBytes,
                        KwBytes.minimalBe(tx.value),
                        tx.data,
                        emptyList<Any>()
                    )
                )
            )
            val hash = KwBytes.keccak256(unsigned)
            val sig = KwBytes.secpSign(priv, hash)
            val signed = KwBytes.concat(
                byteArrayOf(0x02),
                KwBytes.rlpEncode(
                    listOf(
                        KwBytes.minimalBe(BigInteger.valueOf(tx.chainId)),
                        KwBytes.minimalBe(BigInteger.valueOf(tx.nonce)),
                        KwBytes.minimalBe(tx.maxPriorityFeePerGas),
                        KwBytes.minimalBe(tx.maxFeePerGas),
                        KwBytes.minimalBe(tx.gasLimit),
                        toBytes,
                        KwBytes.minimalBe(tx.value),
                        tx.data,
                        emptyList<Any>(),
                        KwBytes.minimalBe(BigInteger.valueOf(sig.v.toLong())),
                        KwBytes.minimalBe(KwBytes.beToBig(sig.r)),
                        KwBytes.minimalBe(KwBytes.beToBig(sig.s))
                    )
                )
            )
            SignedEvmTx("0x" + KwBytes.hex(signed), "0x" + KwBytes.hex(KwBytes.keccak256(signed)))
        } else {
            val unsigned = KwBytes.rlpEncode(
                listOf(
                    KwBytes.minimalBe(BigInteger.valueOf(tx.nonce)),
                    KwBytes.minimalBe(tx.gasPrice),
                    KwBytes.minimalBe(tx.gasLimit),
                    toBytes,
                    KwBytes.minimalBe(tx.value),
                    tx.data,
                    KwBytes.minimalBe(BigInteger.valueOf(tx.chainId)),
                    ByteArray(0),
                    ByteArray(0)
                )
            )
            val hash = KwBytes.keccak256(unsigned)
            val sig = KwBytes.secpSign(priv, hash)
            val vVal = BigInteger.valueOf(tx.chainId * 2L + 35L + sig.v.toLong())
            val signed = KwBytes.rlpEncode(
                listOf(
                    KwBytes.minimalBe(BigInteger.valueOf(tx.nonce)),
                    KwBytes.minimalBe(tx.gasPrice),
                    KwBytes.minimalBe(tx.gasLimit),
                    toBytes,
                    KwBytes.minimalBe(tx.value),
                    tx.data,
                    KwBytes.minimalBe(vVal),
                    KwBytes.minimalBe(KwBytes.beToBig(sig.r)),
                    KwBytes.minimalBe(KwBytes.beToBig(sig.s))
                )
            )
            SignedEvmTx("0x" + KwBytes.hex(signed), "0x" + KwBytes.hex(KwBytes.keccak256(signed)))
        }
    }

    /** EIP-191 personal_sign. */
    fun signPersonalMessage(privHex: String, msg: ByteArray): String {
        val prefix = KwBytes.utf8("\u0019Ethereum Signed Message:\n${msg.size}")
        val digest = KwBytes.keccak256(KwBytes.concat(prefix, msg))
        val sig = KwBytes.secpSign(KwBytes.unhex(privHex), digest)
        val vByte = byteArrayOf((sig.v + 27).toByte())
        return "0x" + KwBytes.hex(KwBytes.concat(sig.r, sig.s, vByte))
    }

    /** ERC-20 transfer(address,uint256) calldata. */
    fun encodeErc20Transfer(toAddr: String, amount: BigInteger): ByteArray {
        val selector = KwBytes.unhex("a9059cbb")
        val addrBytes = KwBytes.unhex(toAddr)
        require(addrBytes.size == 20) { "Bad EVM address" }
        return KwBytes.concat(selector, ByteArray(12), addrBytes, KwBytes.beBytes(amount, 32))
    }

    // ---- EIP-712 eth_signTypedData_v4 ----
    fun signTypedDataV4(privHex: String, typedDataJson: String): String {
        val digest = hashTypedDataV4(JSONObject(typedDataJson))
        val sig = KwBytes.secpSign(KwBytes.unhex(privHex), digest)
        return "0x" + KwBytes.hex(KwBytes.concat(sig.r, sig.s, byteArrayOf((sig.v + 27).toByte())))
    }

    fun hashTypedDataV4(root: JSONObject): ByteArray {
        val typesObj = root.getJSONObject("types")
        val types = LinkedHashMap<String, List<Pair<String, String>>>()
        val keys = typesObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val arr = typesObj.getJSONArray(k)
            val list = ArrayList<Pair<String, String>>(arr.length())
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                list.add(f.getString("name") to f.getString("type"))
            }
            types[k] = list
        }
        val primaryType = root.getString("primaryType")
        val domain = root.getJSONObject("domain")
        val message = root.getJSONObject("message")
        val domainTypes = types["EIP712Domain"] ?: inferDomainTypes(domain)
        val fullTypes = HashMap(types)
        fullTypes["EIP712Domain"] = domainTypes

        val domainHash = hashStruct("EIP712Domain", domain, fullTypes)
        val msgHash = hashStruct(primaryType, message, fullTypes)
        return KwBytes.keccak256(KwBytes.concat(byteArrayOf(0x19, 0x01), domainHash, msgHash))
    }

    private fun inferDomainTypes(domain: JSONObject): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        if (domain.has("name")) out.add("name" to "string")
        if (domain.has("version")) out.add("version" to "string")
        if (domain.has("chainId")) out.add("chainId" to "uint256")
        if (domain.has("verifyingContract")) out.add("verifyingContract" to "address")
        if (domain.has("salt")) out.add("salt" to "bytes32")
        return out
    }

    private fun encodeType(primary: String, types: Map<String, List<Pair<String, String>>>): String {
        val deps = LinkedHashSet<String>()
        fun collect(t: String) {
            val base = t.substringBefore("[")
            if (base == primary || !types.containsKey(base) || !deps.add(base)) return
            for ((_, ft) in types[base]!!) collect(ft)
        }
        for ((_, ft) in types[primary] ?: emptyList()) collect(ft)
        val ordered = listOf(primary) + deps.sorted()
        return ordered.joinToString("") { name ->
            val fields = types[name]!!.joinToString(",") { (fn, ft) -> "$ft $fn" }
            "$name($fields)"
        }
    }

    private fun hashStruct(typeName: String, data: JSONObject, types: Map<String, List<Pair<String, String>>>): ByteArray {
        val typeHash = KwBytes.keccak256(KwBytes.utf8(encodeType(typeName, types)))
        val parts = ArrayList<ByteArray>()
        parts.add(typeHash)
        for ((fn, ft) in types[typeName] ?: emptyList()) {
            val v = if (data.has(fn) && !data.isNull(fn)) data.get(fn) else null
            parts.add(encodeField(ft, v, types))
        }
        return KwBytes.keccak256(KwBytes.concatList(parts))
    }

    private fun encodeField(type: String, value: Any?, types: Map<String, List<Pair<String, String>>>): ByteArray {
        if (type.endsWith("]")) {
            val base = type.substringBeforeLast("[")
            val arr = value as? JSONArray ?: JSONArray()
            val items = (0 until arr.length()).map { encodeField(base, arr.get(it), types) }
            return KwBytes.keccak256(KwBytes.concatList(items))
        }
        if (types.containsKey(type)) {
            return if (value is JSONObject) hashStruct(type, value, types) else ByteArray(32)
        }
        return when {
            type == "string" -> KwBytes.keccak256(KwBytes.utf8(value?.toString() ?: ""))
            type == "bytes" -> KwBytes.keccak256(KwBytes.unhex(value?.toString() ?: ""))
            type == "address" -> {
                val b = KwBytes.unhex(value?.toString() ?: "0x0000000000000000000000000000000000000000")
                KwBytes.concat(ByteArray(32 - b.size), b)
            }
            type == "bool" -> {
                val b = (value == true || value?.toString() == "true")
                KwBytes.beBytes(if (b) BigInteger.ONE else BigInteger.ZERO, 32)
            }
            type.startsWith("bytes") -> {
                val b = KwBytes.unhex(value?.toString() ?: "")
                val out = ByteArray(32)
                System.arraycopy(b, 0, out, 0, minOf(b.size, 32))
                out
            }
            type.startsWith("uint") -> {
                val bi = parseBigInt(value)
                KwBytes.beBytes(bi, 32)
            }
            type.startsWith("int") -> {
                val bi = parseBigInt(value)
                if (bi >= BigInteger.ZERO) KwBytes.beBytes(bi, 32)
                else KwBytes.beBytes(BigInteger.ONE.shiftLeft(256).add(bi), 32)
            }
            else -> throw IllegalArgumentException("Unsupported EIP-712 type: $type")
        }
    }

    private fun parseBigInt(v: Any?): BigInteger {
        if (v == null) return BigInteger.ZERO
        val s = v.toString().trim()
        return if (s.startsWith("0x") || s.startsWith("0X")) BigInteger(s.substring(2), 16) else BigInteger(s)
    }

    /** Decode common EVM calldata (ERC-20 transfer / approve / swap selectors) for the review sheet. */
    fun decodeCalldataSummary(dataHex: String): Pair<String, List<Pair<String, String>>>? {
        val clean = dataHex.removePrefix("0x").removePrefix("0X")
        if (clean.length < 8) return null
        val sel = clean.substring(0, 8).lowercase()
        return when (sel) {
            "a9059cbb" -> if (clean.length >= 136) {
                val to = "0x" + clean.substring(32, 72)
                val amt = BigInteger(clean.substring(72, 136), 16)
                "ERC-20 Transfer" to listOf("To" to to, "Raw amount" to amt.toString())
            } else null
            "095ea7b3" -> if (clean.length >= 136) {
                val spender = "0x" + clean.substring(32, 72)
                val amt = BigInteger(clean.substring(72, 136), 16)
                val isMax = amt >= BigInteger.ONE.shiftLeft(255)
                "Token Approval" to listOf("Spender" to spender, "Allowance" to if (isMax) "Unlimited" else amt.toString())
            } else null
            else -> "Contract Call" to listOf("Selector" to "0x$sel", "Bytes" to "${clean.length / 2}")
        }
    }
}
