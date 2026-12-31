import com.matan.hakrana.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Plays a 3 GB (sparse) file to a pretend DLNA TV: discovery, control, and reading past 2 GB. */
public class FakeTvTest {
    static String uri, state = "NO_MEDIA_PRESENT", target = "", meta = "";
    static int playTries = 0, volume = 10;

    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); System.out.println("ok  " + what); }

    public static void main(String[] a) throws Exception {
        long size = 3L << 30, mark = (5L << 29) + 7;
        File f = File.createTempFile("movie", ".mkv");
        f.deleteOnExit();
        try (RandomAccessFile r = new RandomAccessFile(f, "rw")) { r.setLength(size); r.seek(mark); r.write("HELLO".getBytes()); }

        HttpServer tvHttp = HttpServer.create(new InetSocketAddress(0), 0);
        tvHttp.createContext("/d.xml", x -> reply(x, 200, "<root><device><friendlyName>Hisense test</friendlyName><modelName>M1</modelName><serviceList>"
                + svc("AVTransport", "/av") + svc("RenderingControl", "/rc") + svc("ConnectionManager", "/rc") + "</serviceList></device></root>"));
        tvHttp.createContext("/av", FakeTvTest::control);
        tvHttp.createContext("/rc", FakeTvTest::control);
        tvHttp.start();
        String ip = null;
        NetworkInterface nic = null;
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
            if (n.isUp() && !n.isLoopback() && !n.isPointToPoint() && n.supportsMulticast())
                for (InetAddress i : Collections.list(n.getInetAddresses())) if (i instanceof Inet4Address && ip == null) { ip = i.getHostAddress(); nic = n; }
        check(ip != null, "network interface");
        String loc = "http://" + ip + ":" + tvHttp.getAddress().getPort() + "/d.xml";
        MulticastSocket ssdp = new MulticastSocket(1900);
        ssdp.joinGroup(new InetSocketAddress("239.255.255.250", 1900), nic);
        Thread t = new Thread(() -> { try { while (true) {
            DatagramPacket p = new DatagramPacket(new byte[2048], 2048);
            ssdp.receive(p);
            byte[] m = ("HTTP/1.1 200 OK\r\nLOCATION: " + loc + "\r\nST: x\r\n\r\n").getBytes();
            ssdp.send(new DatagramPacket(m, m.length, p.getSocketAddress()));
        } } catch (IOException e) { } });
        t.setDaemon(true);
        t.start();

        List<Tv> found = Collections.synchronizedList(new ArrayList<>());
        Tv.discover(2500, found::add, System.out::println);
        check(found.size() == 1 && found.get(0).name.equals("Hisense test"), "found the TV once");
        Tv tv = found.get(0);
        check(tv.about.contains("M1") && tv.about.endsWith("formats: video/mp4 video/x-matroska"), "model and formats");

        try (FileInputStream in = new FileInputStream(f); MediaServer s = new MediaServer(in.getChannel(), size, "video/x-matroska", "mkv", System.out::println)) {
            String url = s.url(tv.myAddress());
            tv.load(url, "סרט & <בדיקה>", "video/x-matroska", size);
            check(url.equals(uri), "TV got the address");
            check(meta.contains("סרט &amp;amp; &amp;lt;") && meta.contains("&lt;DIDL-Lite"), "title escaped");
            tv.play();
            check(tv.state().equals("PLAYING") && playTries == 3, "plays after the TV was busy twice");
            long[] p = tv.position();
            check(p[0] == 3723 && p[1] == 7384, "position");
            tv.seek(3600); check(target.equals("01:00:00"), "seek");
            tv.changeVolume(3); check(volume == 13, "volume");

            HttpURLConnection c = get(url, "bytes=" + mark + "-" + (mark + 4), "GET");
            check(c.getResponseCode() == 206 && new String(c.getInputStream().readAllBytes()).equals("HELLO"), "range past 2 GB");
            check(c.getHeaderField("Content-Range").equals("bytes " + mark + "-" + (mark + 4) + "/" + size), "Content-Range");
            c = get(url, "bytes=-10", "GET");
            check(c.getInputStream().readAllBytes().length == 10, "tail range");
            check(get(url, "bytes=" + size + "-", "GET").getResponseCode() == 416, "416 past the end");
            c = get(url, null, "HEAD");
            check(c.getResponseCode() == 200 && c.getContentLengthLong() == size, "HEAD size");
            check(get(url.replace(".mkv", "x.mkv"), null, "GET").getResponseCode() == 404, "nothing else is served");
            long n = 0, t0 = System.nanoTime();
            try (InputStream i = get(url, null, "GET").getInputStream()) { byte[] b = new byte[1 << 20]; for (int k; (k = i.read(b)) > 0; ) n += k; }
            check(n == size, "whole 3 GB in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
        }
        System.out.println("ALL OK");
        System.exit(0);
    }

    static HttpURLConnection get(String u, String range, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection(Proxy.NO_PROXY);
        c.setRequestMethod(method);
        if (range != null) c.setRequestProperty("Range", range);
        return c;
    }
    static String svc(String n, String u) { return "<service><serviceType>urn:schemas-upnp-org:service:" + n + ":1</serviceType><controlURL>" + u + "</controlURL></service>"; }
    static void reply(HttpExchange x, int code, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8); x.sendResponseHeaders(code, b.length); x.getResponseBody().write(b); x.close();
    }
    static String tag(String s, String t) { int i = s.indexOf("<" + t + ">"); return i < 0 ? "" : s.substring(i + t.length() + 2, s.indexOf("</" + t + ">")); }
    static void control(HttpExchange x) throws IOException {
        String b = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String act = x.getRequestHeaders().getFirst("SOAPAction").replaceAll(".*#|\"", ""), r = "";
        switch (act) {
            case "SetAVTransportURI": uri = tag(b, "CurrentURI"); meta = tag(b, "CurrentURIMetaData"); state = "STOPPED"; break;
            case "Play": if (++playTries < 3) { reply(x, 500, "<e><errorCode>701</errorCode></e>"); return; } state = "PLAYING"; break;
            case "GetTransportInfo": r = "<CurrentTransportState>" + state + "</CurrentTransportState>"; break;
            case "GetPositionInfo": r = "<TrackDuration>02:03:04.000</TrackDuration><RelTime>1:02:03</RelTime>"; break;
            case "GetProtocolInfo": r = "<Source></Source><Sink>http-get:*:video/mp4:*,http-get:*:video/x-matroska:*,http-get:*:video/mp4:X</Sink>"; break;
            case "Seek": target = tag(b, "Target"); break;
            case "GetVolume": r = "<CurrentVolume>" + volume + "</CurrentVolume>"; break;
            case "SetVolume": volume = Integer.parseInt(tag(b, "DesiredVolume")); break;
        }
        reply(x, 200, "<s:Envelope><s:Body>" + r + "</s:Body></s:Envelope>");
    }
}
