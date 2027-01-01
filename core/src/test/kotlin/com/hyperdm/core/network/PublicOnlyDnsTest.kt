package com.hyperdm.core.network

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class PublicOnlyDnsTest {

    @Test
    fun validateAddresses_rejectsLoopbackPrivateLinkLocalAndUniqueLocal() {
        val blocked = listOf(
            "127.0.0.1",
            "10.0.0.1",
            "172.16.5.4",
            "192.168.1.1",
            "169.254.169.254",
            "0.0.0.0",
            "::1",
            "fc00::1",
            "fd12:3456:789a::1",
        )
        for (ip in blocked) {
            val addr = InetAddress.getByName(ip)
            assertThrows("Expected $ip to be blocked", UnknownHostException::class.java) {
                PublicOnlyDns.validateAddresses("evil.example", listOf(addr))
            }
        }
    }

    @Test
    fun validateAddresses_allowsPublicAddress() {
        val addr = InetAddress.getByName("93.184.216.34")
        val result = PublicOnlyDns.validateAddresses("example.com", listOf(addr))
        assertThat(result).containsExactly(addr)
    }

    @Test
    fun rejectIfPrivateLiteral_blocksLocalhostAndPrivateIpLiterals() {
        for (host in listOf("localhost", "127.0.0.1", "10.0.0.1", "169.254.169.254", "[::1]", "fc00::1")) {
            assertThrows("Expected $host to be blocked", UnknownHostException::class.java) {
                PublicOnlyDns.rejectIfPrivateLiteral(host)
            }
        }
        PublicOnlyDns.rejectIfPrivateLiteral("example.com")
        PublicOnlyDns.rejectIfPrivateLiteral("93.184.216.34")
    }

    @Test
    fun validateAddresses_rejectsCgnatBenchmarkingReservedAndNat64() {
        val blocked = listOf(
            "100.64.0.1",
            "0.1.2.3",
            "198.18.0.1",
            "240.0.0.1",
            "255.255.255.255",
            "64:ff9b::1",
        )
        for (ip in blocked) {
            val addr = InetAddress.getByName(ip)
            assertThrows("Expected $ip to be blocked", UnknownHostException::class.java) {
                PublicOnlyDns.validateAddresses("evil.example", listOf(addr))
            }
        }
    }

    @Test
    fun rejectIfPrivateLiteral_blocksCgnatBenchmarkingReservedAndNat64Literals() {
        for (host in listOf("100.64.0.1", "0.1.2.3", "198.18.0.1", "240.0.0.1", "255.255.255.255", "[64:ff9b::1]")) {
            assertThrows("Expected $host to be blocked", UnknownHostException::class.java) {
                PublicOnlyDns.rejectIfPrivateLiteral(host)
            }
        }
    }

    @Test
    fun httpClientWithBlockPrivateAddresses_refusesRedirectToLoopbackAndPrivateRange() = runTest {
        val redirectTargets = listOf("http://127.0.0.1:11434/api/tags", "http://10.0.0.1/metadata")
        for (target in redirectTargets) {
            val ok = OkHttpClient.Builder()
                .addNetworkInterceptor { chain ->
                    val req = chain.request()
                    if (req.url.host == "public.example") {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(302)
                            .message("Found")
                            .header("Location", target)
                            .body("".toResponseBody())
                            .build()
                    } else {
                        error("Should never follow redirect to private target: $target")
                    }
                }
                .build()
            val client = HttpClient(client = ok, blockPrivateAddresses = true)

            val thrown = runCatching {
                client.probe(RequestContext(url = "https://public.example/start"))
            }.exceptionOrNull()

            assertThat(thrown).isInstanceOf(UnknownHostException::class.java)
        }
    }
}
