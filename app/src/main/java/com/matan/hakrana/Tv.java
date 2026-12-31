package com.matan.hakrana;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/** A DLNA media renderer (the TV): finding it on the network and controlling it. */
public class Tv {
    static final String AVT = "urn:schemas-upnp-org:service:AVTransport:1";
    static final String RC = "urn:schemas-upnp-org:service:RenderingControl:1";

    public String name, host, location, id;
    /** Model and supported formats, as the TV itself reports them. */
    public String about = "";
    String avUrl, rcUrl, avType = AVT, rcType = RC;

    // ---- finding ----

    public static void discover(int millis, Consumer<Tv> found, Consumer<String> log) {
        List<Thread> threads = new ArrayList<>();
        Set<String> seen = ConcurrentHashMap.newKeySet();
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback() || nic.isPointToPoint()) continue;
                for (InetAddress a : Collections.list(nic.getInetAddresses())) {
                    if (!(a instanceof Inet4Address)) continue;
                    Thread t = new Thread(() -> search(nic, a, millis, seen, found, log));
                    t.start();
                    threads.add(t);
                }
            }
            for (Thread t : threads) t.join(millis + 8000L);
        } catch (IOException | InterruptedException e) { log.accept("discover: " + e); }
    }

    private static void search(NetworkInterface nic, InetAddress me, int millis, Set<String> seen,
                               Consumer<Tv> found, Consumer<String> log) {
        try (MulticastSocket s = new MulticastSocket(new InetSocketAddress(me, 0))) {
            s.setNetworkInterface(nic);
            s.setTimeToLive(4);
            s.setSoTimeout(300);
            log.accept("search from " + me.getHostAddress());
            long start = System.nanoTime(), next = 0;
            byte[] buf = new byte[8192];
            while (System.nanoTime() - start < millis * 1_000_000L) {
                if (System.nanoTime() - start >= next) {
                    for (String st : new String[]{"urn:schemas-upnp-org:device:MediaRenderer:1", AVT}) {
                        byte[] m = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: "
                                + st + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                        s.send(new DatagramPacket(m, m.length, InetAddress.getByName("239.255.255.250"), 1900));
                    }
                    next += 1_500_000_000L;
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { continue; }
                for (String l : new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8).split("\r?\n")) {
                    if (!l.toLowerCase(Locale.ROOT).startsWith("location:")) continue;
                    String loc = l.substring(9).trim();
                    if (!seen.add(loc)) continue;
                    try {
                        Tv tv = describe(loc);
                        log.accept("device " + loc + " " + (tv == null ? "(no AVTransport)" : tv.name));
                        if (tv != null) { found.accept(tv); log.accept(tv.about); }
                    } catch (Exception e) { log.accept("device " + loc + " " + e); }
                }
            }
        } catch (IOException e) { log.accept("search: " + e); }
    }

    static Tv describe(String location) throws Exception {
        URL base = new URL(location);
        HttpURLConnection c = (HttpURLConnection) base.openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(3000);
        c.setReadTimeout(3000);
        Document d;
        try (InputStream in = c.getInputStream()) { d = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in); }
        Tv tv = new Tv();
        tv.host = base.getHost();
        tv.location = location;
        tv.id = text(d, "UDN", location);
        tv.name = text(d, "friendlyName", tv.host);
        String b = text(d, "URLBase", "");
        if (!b.isEmpty()) base = new URL(b);
        tv.about = "model: " + text(d, "manufacturer", "?") + " / " + text(d, "modelName", "?") + " / " + text(d, "modelNumber", "?")
                + " / " + text(d, "modelDescription", "?");
        String cmUrl = null, cmType = null;
        NodeList services = d.getElementsByTagName("service");
        for (int i = 0; i < services.getLength(); i++) {
            Element e = (Element) services.item(i);
            String type = text(e, "serviceType", ""), url = new URL(base, text(e, "controlURL", "")).toString();
            if (type.contains(":AVTransport:")) { tv.avUrl = url; tv.avType = type; }
            if (type.contains(":RenderingControl:")) { tv.rcUrl = url; tv.rcType = type; }
            if (type.contains(":ConnectionManager:")) { cmUrl = url; cmType = type; }
        }
        if (tv.avUrl != null && cmUrl != null) tv.about += "\nformats: " + formats(cmUrl, cmType);
        return tv.avUrl == null ? null : tv;
    }

    private static String formats(String url, String type) {
        try {
            Set<String> all = new TreeSet<>();
            for (String f : tag(soap(url, type, "GetProtocolInfo"), "Sink").split(",")) {
                String[] p = f.split(":");
                if (p.length > 2) all.add(p[2]);
            }
            return String.join(" ", all);
        } catch (IOException e) { return "unknown (" + e.getMessage() + ")"; }
    }

    private static String text(Node n, String tag, String def) {
        NodeList l = n instanceof Document ? ((Document) n).getElementsByTagName(tag) : ((Element) n).getElementsByTagName(tag);
        return l.getLength() == 0 ? def : l.item(0).getTextContent().trim();
    }

    /** The address of this phone as the TV sees it. */
    public String myAddress() throws IOException {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(InetAddress.getByName(host), 9);
            return s.getLocalAddress().getHostAddress();
        }
    }

    // ---- controlling ----

    public void load(String url, String title, String mime, long size, long duration, String subsUrl) throws IOException {
        try { av("Stop"); } catch (IOException e) { /* nothing was playing */ }
        try { av("SetAVTransportURI", "CurrentURI", url, "CurrentURIMetaData", didl(url, title, mime, size, duration, subsUrl)); return; }
        catch (SoapError e) { /* tried again with less */ }
        try { if (subsUrl != null) { av("SetAVTransportURI", "CurrentURI", url, "CurrentURIMetaData", didl(url, title, mime, size, duration, null)); return; } }
        catch (SoapError e) { /* tried again with less */ }
        av("SetAVTransportURI", "CurrentURI", url, "CurrentURIMetaData", "");
    }

    private static String didl(String url, String title, String mime, long size, long duration, String subsUrl) {
        // There is no single standard for external subtitles, so every common way to announce them is used
        String ns = subsUrl == null ? "" : " xmlns:sec=\"http://www.sec.co.kr/\" xmlns:pv=\"http://www.pv.com/pvns/\"";
        String attr = subsUrl == null ? "" : " pv:subtitleFileUri=\"" + esc(subsUrl) + "\" pv:subtitleFileType=\"SRT\"";
        String more = subsUrl == null ? "" : "<res protocolInfo=\"http-get:*:text/srt:*\">" + esc(subsUrl) + "</res>"
                + "<sec:CaptionInfo sec:type=\"srt\">" + esc(subsUrl) + "</sec:CaptionInfo>"
                + "<sec:CaptionInfoEx sec:type=\"srt\">" + esc(subsUrl) + "</sec:CaptionInfoEx>";
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"" + ns + "><item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>"
                + esc(title) + "</dc:title><upnp:class>object.item.videoItem.movie</upnp:class><res protocolInfo=\"http-get:*:" + mime + ":"
                + MediaServer.DLNA + "\" size=\"" + size + "\"" + (duration > 0 ? " duration=\"" + time(duration) + ".000\"" : "") + attr + ">" + esc(url) + "</res>" + more + "</item></DIDL-Lite>";
    }

    public void play() throws IOException {
        for (int i = 0; ; i++) {
            try { av("Play", "Speed", "1"); return; }
            catch (SoapError e) {
                // Some TVs answer "transition not available" until they have opened the file
                if (i == 5) throw e;
                try { Thread.sleep(700); } catch (InterruptedException x) { throw e; }
            }
        }
    }

    public void pause() throws IOException { av("Pause"); }
    public void stop() throws IOException { av("Stop"); }

    private static final String[] SEEKS = {"REL_TIME", "ABS_TIME", "REL_TIME with fraction", "REL_TIME while paused"};
    private int seekWay;

    /**
     * Jumps to a time and checks that the TV really got there. TVs differ in the kind of seek they accept, and some
     * answer OK and do nothing, so each way is tried in turn and the one that worked is used from then on.
     */
    public boolean seek(long sec, java.util.function.LongSupplier requests, Consumer<String> log) throws IOException {
        for (int k = 0; k < SEEKS.length; k++) {
            int way = (seekWay + k) % SEEKS.length;
            long before = position()[0], asked = requests.getAsLong(), now = before;
            try {
                if (way == 3) pause();
                av("Seek", "Unit", way == 1 ? "ABS_TIME" : "REL_TIME", "Target", time(sec) + (way == 2 ? ".000" : ""));
            } catch (SoapError e) {
                log.accept("seek " + SEEKS[way] + ": " + e.getMessage());
                if (way == 3) resume(log);
                continue;
            }
            if (way == 3) resume(log);
            boolean ok = before > 0 && Math.abs(before - sec) <= 8;
            for (int i = 0; i < 10 && !ok; i++) {
                try { Thread.sleep(400); } catch (InterruptedException e) { return false; }
                now = position()[0];
                // Without a reported position, a new read of the file is the sign that the TV jumped
                ok = now > 0 ? Math.abs(now - sec) <= 15 && Math.abs(now - sec) * 2 < Math.abs(before - sec)
                        : requests.getAsLong() > asked;
            }
            log.accept("seek " + SEEKS[way] + " " + before + " -> " + sec + ", now " + now + (ok ? " OK" : " ignored"));
            if (ok) { seekWay = way; return true; }
        }
        return false;
    }

    private void resume(Consumer<String> log) throws IOException {
        try { av("Play", "Speed", "1"); } catch (SoapError e) { log.accept("resume: " + e.getMessage()); }
    }

    /** What the TV says about itself while playing, for the report. */
    public String playbackInfo() throws IOException {
        String r;
        try { r = "actions: " + tag(av("GetCurrentTransportActions"), "Actions"); } catch (SoapError e) { r = "actions: " + e.getMessage(); }
        String p = av("GetPositionInfo");
        return r + "\nposition: Rel=" + tag(p, "RelTime") + " Abs=" + tag(p, "AbsTime") + " Dur=" + tag(p, "TrackDuration");
    }
    public String state() throws IOException { return tag(av("GetTransportInfo"), "CurrentTransportState"); }

    /** {position, duration} in seconds; -1 when the TV does not say. */
    public long[] position() throws IOException {
        String r = av("GetPositionInfo");
        return new long[]{seconds(tag(r, "RelTime")), seconds(tag(r, "TrackDuration"))};
    }

    public int volume() throws IOException {
        if (rcUrl == null) throw new IOException("no RenderingControl");
        try { return Integer.parseInt(tag(soap(rcUrl, rcType, "GetVolume", "Channel", "Master"), "CurrentVolume")); }
        catch (NumberFormatException e) { throw new IOException("no volume"); }
    }

    public int changeVolume(int by) throws IOException { return setVolume(volume() + by); }

    public int setVolume(int to) throws IOException {
        if (rcUrl == null) throw new IOException("no RenderingControl");
        int v = Math.max(0, Math.min(100, to));
        soap(rcUrl, rcType, "SetVolume", "Channel", "Master", "DesiredVolume", "" + v);
        return v;
    }

    private String av(String action, String... args) throws IOException { return soap(avUrl, avType, action, args); }

    static class SoapError extends IOException { SoapError(String m) { super(m); } }

    private static String soap(String url, String type, String action, String... args) throws IOException {
        try { return send(url, type, action, args); }
        catch (SoapError | SocketTimeoutException | ConnectException e) { throw e; }
        // The TV hung up in the middle. Every command here is safe to send twice
        catch (IOException e) { return send(url, type, action, args); }
    }

    private static String send(String url, String type, String action, String... args) throws IOException {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action + " xmlns:u=\"" + type + "\">"
                + (action.equals("GetProtocolInfo") ? "" : "<InstanceID>0</InstanceID>"));
        for (int i = 0; i < args.length; i += 2) b.append('<').append(args[i]).append('>').append(esc(args[i + 1])).append("</").append(args[i]).append('>');
        byte[] body = b.append("</u:").append(action).append("></s:Body></s:Envelope>").toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(4000);
        c.setReadTimeout(10000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
        c.setRequestProperty("SOAPAction", "\"" + type + "#" + action + "\"");
        // TVs close idle connections without notice, so none is kept for the next command
        c.setRequestProperty("Connection", "close");
        c.setFixedLengthStreamingMode(body.length);
        try (OutputStream o = c.getOutputStream()) { o.write(body); }
        int code = c.getResponseCode();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
            byte[] buf = new byte[4096];
            for (int n; in != null && (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
        String r = new String(out.toByteArray(), StandardCharsets.UTF_8);
        if (code >= 400) throw new SoapError(action + " " + code + " " + tag(r, "errorCode") + " " + tag(r, "errorDescription"));
        return r;
    }

    static String tag(String xml, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<(?:\\w+:)?" + name + "(?:\\s[^>]*)?>([^<]*)<").matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }

    public static String time(long s) { return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60); }

    static long seconds(String t) {
        try {
            String[] p = t.split("\\.")[0].split(":");
            return Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60 + Long.parseLong(p[2]);
        } catch (RuntimeException e) { return -1; }
    }
}
