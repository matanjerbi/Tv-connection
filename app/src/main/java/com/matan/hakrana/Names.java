package com.matan.hakrana;

import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;

/** Plain text work: series episodes in file names, and the encoding of subtitle files. */
public class Names {
    private static final Pattern[] EPISODE = {
        Pattern.compile("^(.*?)\\bs(\\d{1,2})[ ._-]*e(\\d{1,3})(?!\\d).*", Pattern.CASE_INSENSITIVE),
        Pattern.compile("^(.*?)(?<!\\d)(\\d{1,2})x(\\d{2,3})(?!\\d).*", Pattern.CASE_INSENSITIVE),
        Pattern.compile("^(.*?)עונה[ ._-]*(\\d{1,2})[ ._-]*פרק[ ._-]*(\\d{1,3})(?!\\d).*"),
        Pattern.compile("^(.*?)()(?:פרק|\\bepisode|\\bep)[ ._-]*(\\d{1,3})(?!\\d).*", Pattern.CASE_INSENSITIVE),
    };

    /** {series, season * 1000 + episode}, or null when the name is not of an episode. */
    static String[] episode(String name) {
        for (Pattern p : EPISODE) {
            Matcher m = p.matcher(name);
            if (!m.matches()) continue;
            String series = m.group(1).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
            int season = m.group(2).isEmpty() ? 1 : Integer.parseInt(m.group(2));
            return new String[]{series, "" + (season * 1000 + Integer.parseInt(m.group(3)))};
        }
        return null;
    }

    /** Index in names of the episode that follows, or -1. */
    public static int next(String current, List<String> names) {
        String[] c = episode(current);
        if (c == null) return -1;
        int best = -1, bestNumber = Integer.MAX_VALUE;
        for (int i = 0; i < names.size(); i++) {
            String[] e = episode(names.get(i));
            if (e == null || !e[0].equals(c[0])) continue;
            int n = Integer.parseInt(e[1]);
            if (n > Integer.parseInt(c[1]) && n < bestNumber) { best = i; bestNumber = n; }
        }
        return best;
    }

    /** Hebrew subtitle files are often in the old Windows encoding; TVs show those as gibberish. */
    public static byte[] utf8(byte[] in) {
        String s;
        if (in.length > 1 && (in[0] & 255) == 0xFF && (in[1] & 255) == 0xFE) s = new String(in, StandardCharsets.UTF_16LE);
        else if (in.length > 1 && (in[0] & 255) == 0xFE && (in[1] & 255) == 0xFF) s = new String(in, StandardCharsets.UTF_16BE);
        else try {
            s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(in)).toString();
        } catch (CharacterCodingException e) { s = new String(in, Charset.forName("windows-1255")); }
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        // The leading mark tells the TV that this is UTF-8
        return ("\uFEFF" + s).getBytes(StandardCharsets.UTF_8);
    }
}
