package com.virtus.sozklip.ai

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException

/** Sistem DNS'i ara ara çözemezse (UnknownHost) Cloudflare/Google DNS-over-HTTPS ile çözer. */
object SafeDns {
    fun create(): Dns {
        val boot = OkHttpClient.Builder().build()
        val cf = DnsOverHttps.Builder().client(boot).url("https://1.1.1.1/dns-query".toHttpUrl())
            .bootstrapDnsHosts(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("1.0.0.1")).build()
        val gg = DnsOverHttps.Builder().client(boot).url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("8.8.4.4")).build()
        return object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                try { return Dns.SYSTEM.lookup(hostname) } catch (_: UnknownHostException) { }
                try { return cf.lookup(hostname) } catch (_: Exception) { }
                try { return gg.lookup(hostname) } catch (_: Exception) { }
                return Dns.SYSTEM.lookup(hostname)
            }
        }
    }
}
