import java.nio.file.*; import java.security.*; import java.util.*;

/** Writes update.json, which tells installed copies about a new version, signed with the private release key.
 *  java scripts/Release.java <version> <notes> <JCIPTV.apk> <JCIPTV-Setup.exe> <output>     (or just "key" to print the public key) */
public class Release {
    public static void main(String[] a) throws Exception {
        var p = new Properties(); try (var in = Files.newInputStream(Path.of("keystore.properties"))) { p.load(in); }
        var pass = p.getProperty("password").toCharArray(); var ks = KeyStore.getInstance(new java.io.File(p.getProperty("file")), pass);
        if (a[0].equals("key")) { System.out.println(Base64.getEncoder().encodeToString(ks.getCertificate("jciptv").getPublicKey().getEncoded())); return; }
        var json = "{\"version\":\"" + a[0] + "\",\"notes\":\"" + a[1].replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\",\"android\":" + file(a[2]) + ",\"windows\":" + file(a[3]) + "}";
        var s = Signature.getInstance("SHA256withRSA"); s.initSign((PrivateKey) ks.getKey("jciptv", pass)); s.update(json.getBytes("UTF-8"));
        Files.writeString(Path.of(a[4]), json + "\n" + Base64.getEncoder().encodeToString(s.sign()) + "\n");
    }
    static String file(String f) throws Exception {
        var b = Files.readAllBytes(Path.of(f));
        return "{\"name\":\"" + Path.of(f).getFileName() + "\",\"size\":" + b.length + ",\"sha256\":\"" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)) + "\"}";
    }
}
