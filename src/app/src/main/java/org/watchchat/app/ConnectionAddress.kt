package org.watchchat.app

import java.net.URI
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object ConnectionAddress {
    fun internetUrl(value: String): String {
        val input = value.trim()
        val address = runCatching { URI(if ("://" in input) input else "https://$input") }.getOrNull()
        require(address != null) { "请输入外网域名或 IP，可带端口" }
        require(address.scheme.equals("https",ignoreCase=true) && address.host != null &&
            address.rawUserInfo == null && address.rawQuery == null && address.rawFragment == null &&
            address.rawPath in listOf("","/") && (address.port == -1 || address.port in 1..65535) &&
            !address.rawAuthority.endsWith(":")) { "请输入外网域名或 IP，可带端口" }
        return "https://"+address.rawAuthority
    }

    fun internetCode(value: String): String {
        val code = value.filterNot(Char::isWhitespace)
        require(code.matches(Regex("[0-9]{10}"))) { "请输入电脑显示的 10 位数字配对码" }
        return code
    }

    fun internetProof(code: String, role: String, pin: String, nonce: String, vararg fields: String): String {
        val salt = listOf("watch-internet-v2",pin,nonce).joinToString("\n").toByteArray(Charsets.US_ASCII)
        val password = PBEKeySpec(code.toCharArray(),salt,200_000,256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(password).encoded }
            finally { password.clearPassword() }
        val message = (listOf("watch-internet-v2",role,pin,nonce)+fields).joinToString("\n")
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key,"HmacSHA256"))
            doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
    /** A desktop launch hint only prioritizes a matching mDNS address. */
    fun lanScanHint(value: String): String? {
        val address = runCatching { URI(value) }.getOrNull() ?: return null
        val host = address.host ?: return null
        val isIp = host.matches(Regex("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")) ||
            host.matches(Regex("\\[[0-9a-fA-F:.]+\\]"))
        return value.takeIf { isIp && address.port in 1..65535 && it == "https://$host:${address.port}" }
    }

    /** Pick an address on the watch's Wi-Fi subnet, never a PC's virtual adapter. */
    fun lanAddress(addresses:List<String>,subnets:List<Pair<String,Int>>):String? {
        fun ipv4(value:String):Long? {
            val parts=value.split('.');if(parts.size!=4)return null
            var bits=0L
            for(part in parts) { val n=part.toIntOrNull() ?: return null;if(n !in 0..255)return null;bits=(bits shl 8) or n.toLong() }
            return bits
        }
        return addresses.firstOrNull { candidate ->
            val bits=ipv4(candidate)
            bits!=null && subnets.any { (local,prefix) ->
                val own=ipv4(local);val mask=if(prefix in 1..32)(0xffffffffL shl (32-prefix)) and 0xffffffffL else 0L
                own!=null && mask!=0L && (bits and mask)==(own and mask)
            }
        }
    }
    fun hash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
