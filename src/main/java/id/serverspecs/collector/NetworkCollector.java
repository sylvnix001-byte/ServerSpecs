package id.serverspecs.collector;

import oshi.SystemInfo;
import oshi.hardware.NetworkIF;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mengumpulkan informasi koneksi jaringan lengkap:
 * - Antarmuka aktif (nama, MAC, MTU, Link Speed, Rx/Tx, IPv4/IPv6 lokal)
 * - IPv4 & IPv6 publik dengan fallback multi-provider
 * - ISP, Organisasi, ASN, Provider VPS/Datacenter, Lokasi, Timezone, Flag Hosting/Proxy
 * - DNS Resolver & uji jangkauan TCP ke Cloudflare / Google DNS / Mojang
 */
public final class NetworkCollector {

    public record InterfaceInfo(
            String name,
            String displayName,
            String mac,
            int mtu,
            long linkSpeedBps,
            List<String> ipv4List,
            List<String> ipv6List,
            long bytesRecv,
            long bytesSent,
            long packetsRecv,
            long packetsSent,
            String status
    ) {}

    public record PublicIpMeta(
            String ipv4,
            String ipv6,
            String isp,
            String org,
            String asn,
            String provider,
            String location,
            String timezone,
            String hostingFlag,
            String sourceApi
    ) {}

    public record ConnectivityProbe(
            String label,
            String host,
            int port,
            boolean reachable,
            long latencyMs
    ) {}

    public record NetworkSnapshot(
            String localIpv4,
            List<InterfaceInfo> interfaces,
            List<String> dnsServers,
            PublicIpMeta publicMeta,
            List<ConnectivityProbe> probes
    ) {}

    private final HttpClient httpClient;

    public NetworkCollector() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(6))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public NetworkSnapshot collectFullNetwork() {
        List<InterfaceInfo> interfaces = collectInterfaces();
        String localIpv4 = resolvePrimaryLocalIpv4(interfaces);
        List<String> dns = collectDnsServers();
        PublicIpMeta meta = fetchPublicIpMeta();
        List<ConnectivityProbe> probes = List.of(
                probeTcp("Cloudflare DNS", "1.1.1.1", 443),
                probeTcp("Google DNS", "8.8.8.8", 443),
                probeTcp("Mojang Session", "sessionserver.mojang.com", 443)
        );
        return new NetworkSnapshot(localIpv4, interfaces, dns, meta, probes);
    }

    public PublicIpMeta fetchPublicIpMeta() {
        String ipv4 = "Tidak tersedia";
        String ipv6 = "Tidak tersedia";
        String isp = "Tidak tersedia";
        String org = "Tidak tersedia";
        String asn = "Tidak tersedia";
        String location = "Tidak tersedia";
        String timezone = "Tidak tersedia";
        String hostingFlag = "Tidak diketahui";
        String sourceApi = "-";

        // 1) Primary: ipinfo.io
        String ipinfo = httpGet("https://ipinfo.io/json");
        if (ipinfo != null && ipinfo.contains("\"ip\"")) {
            String ip = jsonString(ipinfo, "ip");
            if (ip != null && isIpv4(ip)) ipv4 = ip;
            String rawOrg = jsonString(ipinfo, "org");
            if (rawOrg != null && !rawOrg.isBlank()) {
                org = rawOrg;
                isp = rawOrg;
                if (rawOrg.startsWith("AS") && rawOrg.contains(" ")) {
                    int sp = rawOrg.indexOf(' ');
                    asn = rawOrg.substring(0, sp);
                    isp = rawOrg.substring(sp + 1);
                }
            }
            String city = jsonString(ipinfo, "city");
            String region = jsonString(ipinfo, "region");
            String country = jsonString(ipinfo, "country");
            String loc = joinNonEmpty(", ", city, region, country);
            if (!loc.isBlank()) location = loc;
            String tz = jsonString(ipinfo, "timezone");
            if (tz != null && !tz.isBlank()) timezone = tz;
            sourceApi = "ipinfo.io";
        }

        // 2) Fallback / Pengayaan metadata: ip-api.com (untuk ISP, ASN, flag hosting/proxy)
        String ipApi = httpGet("http://ip-api.com/json/?fields=status,query,org,isp,as,city,regionName,countryCode,timezone,hosting,proxy");
        if (ipApi != null && ipApi.contains("\"success\"")) {
            if (ipv4.equals("Tidak tersedia")) {
                String q = jsonString(ipApi, "query");
                if (q != null && isIpv4(q)) ipv4 = q;
            }
            String apiIsp = jsonString(ipApi, "isp");
            String apiOrg = jsonString(ipApi, "org");
            String apiAs = jsonString(ipApi, "as");
            if (isp.equals("Tidak tersedia") && apiIsp != null) isp = apiIsp;
            if (org.equals("Tidak tersedia") && apiOrg != null) org = apiOrg;
            if (asn.equals("Tidak tersedia") && apiAs != null) {
                asn = apiAs.contains(" ") ? apiAs.substring(0, apiAs.indexOf(' ')) : apiAs;
            }
            if (location.equals("Tidak tersedia")) {
                String loc = joinNonEmpty(", ", jsonString(ipApi, "city"), jsonString(ipApi, "regionName"), jsonString(ipApi, "countryCode"));
                if (!loc.isBlank()) location = loc;
            }
            if (timezone.equals("Tidak tersedia")) {
                String tz = jsonString(ipApi, "timezone");
                if (tz != null && !tz.isBlank()) timezone = tz;
            }
            Boolean hosting = jsonBoolean(ipApi, "hosting");
            Boolean proxy = jsonBoolean(ipApi, "proxy");
            if (hosting != null || proxy != null) {
                List<String> flags = new ArrayList<>();
                if (Boolean.TRUE.equals(hosting)) flags.add("Datacenter / VPS");
                else if (Boolean.FALSE.equals(hosting)) flags.add("Residential / Office");
                if (Boolean.TRUE.equals(proxy)) flags.add("Proxy/VPN");
                hostingFlag = flags.isEmpty() ? "Normal" : String.join(" · ", flags);
            }
            if (sourceApi.equals("-")) sourceApi = "ip-api.com";
            else sourceApi += " + ip-api.com";
        }

        // 3) Fallback tambahan: ipwho.is
        if (ipv4.equals("Tidak tersedia")) {
            String ipwho = httpGet("https://ipwho.is/");
            if (ipwho != null && ipwho.contains("\"ip\"")) {
                String ip = jsonString(ipwho, "ip");
                if (ip != null && isIpv4(ip)) ipv4 = ip;
                if (isp.equals("Tidak tersedia")) {
                    String s = jsonString(ipwho, "isp");
                    if (s != null) isp = s;
                }
                if (org.equals("Tidak tersedia")) {
                    String s = jsonString(ipwho, "org");
                    if (s != null) org = s;
                }
                if (location.equals("Tidak tersedia")) {
                    String loc = joinNonEmpty(", ", jsonString(ipwho, "city"), jsonString(ipwho, "region"), jsonString(ipwho, "country_code"));
                    if (!loc.isBlank()) location = loc;
                }
                sourceApi = "ipwho.is";
            }
        }

        // 4) Dedicated IPv4 fallback jika metadata gagal
        if (ipv4.equals("Tidak tersedia")) {
            String rawV4 = httpGet("https://api4.ipify.org");
            if (rawV4 == null || !isIpv4(rawV4.trim())) {
                rawV4 = httpGet("https://ipv4.icanhazip.com");
            }
            if (rawV4 != null && isIpv4(rawV4.trim())) {
                ipv4 = rawV4.trim();
                if (sourceApi.equals("-")) sourceApi = "ipify";
            }
        }

        // 5) Dedicated IPv6 check (graceful, cepat timeout jika tidak ada IPv6)
        String rawV6 = httpGetShort("https://api6.ipify.org", 3);
        if (rawV6 != null && rawV6.trim().contains(":")) {
            ipv6 = rawV6.trim();
        }

        String provider = detectProvider(isp, org, asn);
        return new PublicIpMeta(ipv4, ipv6, isp, org, asn, provider, location, timezone, hostingFlag, sourceApi);
    }

    public List<InterfaceInfo> collectInterfaces() {
        List<InterfaceInfo> result = new ArrayList<>();
        try {
            SystemInfo si = new SystemInfo();
            List<NetworkIF> nifs = si.getHardware().getNetworkIFs(false);
            for (NetworkIF nif : nifs) {
                try {
                    nif.updateAttributes();
                    String name = nif.getName();
                    if (name == null || name.equalsIgnoreCase("lo") || name.startsWith("lo")) continue;

                    List<String> v4 = Arrays.asList(nif.getIPv4addr());
                    List<String> v6 = Arrays.asList(nif.getIPv6addr());
                    if (v4.isEmpty() && v6.isEmpty() && nif.getBytesRecv() == 0 && nif.getBytesSent() == 0) {
                        continue;
                    }

                    String status = nif.getIfOperStatus() != null ? nif.getIfOperStatus().name() : "UNKNOWN";
                    result.add(new InterfaceInfo(
                            name,
                            nif.getDisplayName(),
                            nif.getMacaddr(),
                            (int) nif.getMTU(),
                            nif.getSpeed(),
                            v4,
                            v6,
                            nif.getBytesRecv(),
                            nif.getBytesSent(),
                            nif.getPacketsRecv(),
                            nif.getPacketsSent(),
                            status
                    ));
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}

        // Fallback via JDK NetworkInterface jika OSHI tidak mengembalikan apa pun
        if (result.isEmpty()) {
            try {
                Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();
                while (nets != null && nets.hasMoreElements()) {
                    NetworkInterface ni = nets.nextElement();
                    if (ni.isLoopback() || !ni.isUp()) continue;
                    List<String> v4 = new ArrayList<>();
                    List<String> v6 = new ArrayList<>();
                    Enumeration<InetAddress> addrs = ni.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        InetAddress addr = addrs.nextElement();
                        if (addr instanceof Inet4Address) v4.add(addr.getHostAddress());
                        else v6.add(addr.getHostAddress());
                    }
                    result.add(new InterfaceInfo(
                            ni.getName(), ni.getDisplayName(), formatMac(ni.getHardwareAddress()),
                            ni.getMTU(), -1L, v4, v6, -1L, -1L, -1L, -1L, "UP"
                    ));
                }
            } catch (Throwable ignored) {}
        }

        return result;
    }

    private String resolvePrimaryLocalIpv4(List<InterfaceInfo> interfaces) {
        for (InterfaceInfo info : interfaces) {
            for (String ip : info.ipv4List()) {
                if (ip != null && !ip.startsWith("127.")) return ip;
            }
        }
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Throwable ignored) {
            return "Tidak tersedia";
        }
    }

    private List<String> collectDnsServers() {
        Set<String> dns = new LinkedHashSet<>();
        try {
            Path resolv = Path.of("/etc/resolv.conf");
            if (Files.isReadable(resolv)) {
                for (String line : Files.readAllLines(resolv)) {
                    String t = line.trim();
                    if (t.startsWith("nameserver ")) {
                        String ip = t.substring("nameserver ".length()).trim().split("\\s+")[0];
                        if (!ip.isBlank()) dns.add(ip);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return new ArrayList<>(dns);
    }

    private ConnectivityProbe probeTcp(String label, String host, int port) {
        long start = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 3000);
            long ms = (System.nanoTime() - start) / 1_000_000L;
            return new ConnectivityProbe(label, host, port, true, ms);
        } catch (Throwable ignored) {
            return new ConnectivityProbe(label, host, port, false, -1L);
        }
    }

    private String detectProvider(String isp, String org, String asn) {
        String s = (isp + " " + org + " " + asn).toLowerCase(Locale.ROOT);
        if (s.contains("amazon") || s.contains("aws")) return "Amazon Web Services (AWS)";
        if (s.contains("google cloud") || s.contains("as15169") || s.contains("as396982")) return "Google Cloud (GCP)";
        if (s.contains("microsoft") || s.contains("azure")) return "Microsoft Azure";
        if (s.contains("oracle")) return "Oracle Cloud (OCI)";
        if (s.contains("digitalocean")) return "DigitalOcean";
        if (s.contains("hetzner")) return "Hetzner";
        if (s.contains("ovh")) return "OVHcloud";
        if (s.contains("vultr") || s.contains("choopa")) return "Vultr";
        if (s.contains("linode") || s.contains("akamai")) return "Linode / Akamai";
        if (s.contains("contabo")) return "Contabo";
        if (s.contains("alibaba") || s.contains("aliyun")) return "Alibaba Cloud";
        if (s.contains("tencent")) return "Tencent Cloud";
        if (s.contains("cloudflare")) return "Cloudflare";
        if (s.contains("pterodactyl")) return "Pterodactyl Hosting";
        if (s.contains("biznet")) return "Biznet / Biznet Gio";
        if (s.contains("idcloudhost")) return "IDCloudHost";
        if (s.contains("telkom") || s.contains("indihome") || s.contains("as7713")) return "Telkom / IndiHome";
        if (s.contains("cbn")) return "CBN Internet";
        if (s.contains("firstmedia") || s.contains("link net")) return "First Media / Link Net";
        if (s.contains("myrepublic")) return "MyRepublic";
        if (s.contains("niagahoster") || s.contains("hostinger")) return "Hostinger / Niagahoster";
        if (s.contains("scaleway")) return "Scaleway";
        if (s.contains("upcloud")) return "UpCloud";
        return isp != null && !isp.equals("Tidak tersedia") ? isp : org;
    }

    private String httpGet(String url) {
        return httpGetShort(url, 6);
    }

    private String httpGetShort(String url, int timeoutSeconds) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("User-Agent", "ServerSpecs/2.0 (Minecraft Paper Diagnostic)")
                    .header("Accept", "application/json,text/plain,*/*")
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return resp.body();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String jsonString(String json, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
        Matcher m = p.matcher(json);
        if (m.find()) {
            return m.group(1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                    .replace("\\/", "/");
        }
        return null;
    }

    private static Boolean jsonBoolean(String json, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(true|false)", Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(json);
        if (m.find()) {
            return Boolean.parseBoolean(m.group(1));
        }
        return null;
    }

    private static boolean isIpv4(String s) {
        return s.matches("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$");
    }

    private static String formatMac(byte[] mac) {
        if (mac == null || mac.length == 0) return "-";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < mac.length; i++) {
            if (i > 0) sb.append(':');
            sb.append(String.format("%02X", mac[i]));
        }
        return sb.toString();
    }

    private static String joinNonEmpty(String sep, String... items) {
        List<String> list = new ArrayList<>();
        for (String item : items) {
            if (item != null && !item.isBlank()) list.add(item.trim());
        }
        return String.join(sep, list);
    }
}
